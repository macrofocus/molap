/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.quotingHint
import org.molap.dataframe.readValues
import org.molap.expression.ColumnExpression
import org.molap.expression.ConcatExpression
import org.molap.expression.Expression
import org.molap.expression.ExpressionParser
import org.molap.expression.ExpressionVisitor
import org.molap.expression.FunctionExpression
import org.molap.expression.FunctionTable
import org.molap.expression.IS_FALSE
import org.molap.expression.IS_TRUE
import org.molap.expression.LOGIC
import org.molap.expression.ParseException
import org.molap.expression.Schema
import org.molap.expression.TIME_CLASSES
import org.molap.expression.TO_NUMBER
import org.molap.expression.TypeLib
import org.molap.expression.classesOf
import org.molap.expression.commonTime
import org.molap.expression.hasTimeOfDay
import org.molap.expression.instantOrNull
import org.molap.expression.timeFunction
import org.molap.subset.RangeOrder
import kotlin.reflect.KClass

// The expressions of a query (spans of its tokens) translated to MOLAP's expression language: the columns they name
// resolved to those of the data frame they are computed on (as [name]), the aggregate functions replaced by the
// columns of their results, the SQL forms MOLAP's language lacks rewritten (|| to +, CAST, DATE '…', ROUND(x, n)).

internal typealias AnyFrame = DataFrame<Any?, String, Any?>

@Suppress("UNCHECKED_CAST")
internal fun DataFrame<*, String, *>.anyFrame(): AnyFrame = this as AnyFrame

/**
 * A column of a relation (the rows of a FROM): [name] as queries name it, after the [qualifier] of its table, the
 * column [actual] of the data frame. [star]: listed by `*`; [qualifiedOnly]: named only with its qualifier (the columns
 * of a JOIN … USING, whose unqualified name is the column merged from both).
 *
 * @author Luc Girardin
 */
internal class RelColumn(val qualifier: String?, val name: String, val actual: String, val star: Boolean = true, val qualifiedOnly: Boolean = false, val isNull: Boolean = false) {
    fun with(actual: String = this.actual, star: Boolean = this.star, qualifiedOnly: Boolean = this.qualifiedOnly) =
        RelColumn(qualifier, name, actual, star, qualifiedOnly, isNull)
}

/**
 * The rows of a FROM: a data frame, with the columns that queries can name.
 *
 * @author Luc Girardin
 */
internal class Relation(val frame: AnyFrame, val columns: List<RelColumn>)

/**
 * An expression translated: its [text] in MOLAP's language, the column it is if only one ([bare]).
 *
 * @author Luc Girardin
 */
internal class Translated(val text: String, val bare: String?, val references: Int)

/**
 * A GROUP BY expression: the column it is computed into, its tokens normalized to recognize it elsewhere, and how strongly its operators
 * bind (its [level]: 0 for AND, OR and NOT, 1 for comparisons, 2 for ||, 3 for arithmetic).
 *
 * @author Luc Girardin
 */
internal class GroupKey(val norms: List<String>, val column: String, val simple: Boolean, val atomic: Boolean, val level: Int = 4)

/**
 * The aggregate functions.
 *
 * @author Luc Girardin
 */
internal enum class AggKind { COUNT_STAR, COUNT, COUNT_DISTINCT, SUM, AVG, MIN, MAX, MEDIAN, QUANTILE, STDDEV_SAMP, STDDEV_POP, VAR_SAMP, VAR_POP, FIRST, LAST }

/**
 * An aggregation of the column [column] (null for COUNT(*)) into the column [into].
 *
 * @author Luc Girardin
 */
internal class AggSpec(val kind: AggKind, val column: String?, val parameter: Double, val into: String)

/**
 * The aggregations a query asks for, over the rows of [source] (the columns of their arguments added to it as they are
 * met), grouped by the [keys].
 *
 * @author Luc Girardin
 */
internal class AggState(var source: AnyFrame, val keys: List<GroupKey>) {
    val specs = ArrayList<AggSpec>()
    val bySignature = HashMap<String, String>()
    val argumentColumns = HashMap<String, String>()
}

/**
 * Where an expression is translated: the columns of [rel]; after the aggregation if [agg] is not null (the columns of
 * the groups and of the aggregations, the aggregate functions allowed); [aliases] the columns of the items of the
 * SELECT by their lower-case names (for HAVING and ORDER BY), of the classes [typeOfItem] gives.
 *
 * @author Luc Girardin
 */
internal class Ctx(val rel: Relation, val clause: String, val agg: AggState? = null, val aliases: Map<String, String> = emptyMap(), private val typeOfItem: (String) -> KClass<*> = { Any::class }) {
    private val names by lazy { rel.frame.columns().toHashSet() }

    /** Whether a column has dates or times. */
    val hasTimes: Boolean by lazy { rel.frame.columns().any { rel.frame.getColumnClass(it) in TIME_CLASSES } }

    /** The class of the values of the [column]: of the rows, of the groups or an aggregation; Any if it is not known here. */
    fun typeOf(column: String): KClass<*> {
        val spec = agg?.specs?.firstOrNull { it.into == column }
        return when {
            spec != null -> if (spec.kind in PICKED_KINDS) typeOf(spec.column!!) else Number::class
            column in names || agg?.keys?.any { it.column == column } == true || agg?.argumentColumns?.containsValue(column) == true -> (agg?.source ?: rel.frame).getColumnClass(column)
            aliases.containsValue(column) -> typeOfItem(column)
            else -> Any::class
        }
    }

    private companion object {
        /** The aggregations that give one of the values themselves. */
        val PICKED_KINDS = setOf(AggKind.MIN, AggKind.MAX, AggKind.FIRST, AggKind.LAST)
    }
}

/**
 * The base of the translators of queries: gives the names of the intermediate columns, and the errors with their place
 * in the query.
 *
 * @author Luc Girardin
 */
internal abstract class SqlTranslator(protected val query: String, protected val tokens: List<SqlToken>) {
    private var counter = 0

    /** A name for a column of its own, not met in queries. */
    protected fun fresh(prefix: String): String = "__sql_$prefix${counter++}"

    protected fun error(message: String, position: Int): Nothing = throw SqlException(message, query, position)

    protected fun error(message: String, token: SqlToken): Nothing = throw SqlException(message, query, token.position)

    // ---- columns -------------------------------------------------------------------------------------------------

    /** The column of [rel] named [name] (after [qualifier] if not null), null if none; ambiguous names fail. */
    protected fun resolve(rel: Relation, qualifier: String?, name: String, position: Int): String? {
        fun candidates(exact: Boolean) = rel.columns.filter { c ->
            (if (qualifier == null) !c.qualifiedOnly else c.qualifier?.equals(qualifier, ignoreCase = true) == true) &&
                (if (exact) c.name == name else c.name.equals(name, ignoreCase = true))
        }.map { it.actual }.distinct()
        val found = candidates(true).ifEmpty { candidates(false) }
        if (found.size > 1) error("Ambiguous column '$name': qualify it with the name of its table", position)
        return found.firstOrNull()
    }

    private fun resolveQuietly(rel: Relation, qualifier: String?, name: String): String? = try {
        resolve(rel, qualifier, name, 0)
    } catch (e: SqlException) {
        null
    }

    protected fun unknownColumn(rel: Relation, qualifier: String?, name: String, position: Int): Nothing {
        val known = rel.columns.filter { !it.qualifiedOnly || qualifier != null }.joinToString { "'${it.qualifier?.let { q -> "$q." } ?: ""}${it.name}'" }
        if (qualifier != null && rel.columns.none { it.qualifier.equals(qualifier, ignoreCase = true) }) {
            error("Unknown table '$qualifier'", position)
        }
        error("Unknown column '${qualifier?.let { "$it." } ?: ""}$name'; the columns are $known" + quotingHint(listOf(name), rel.columns.map { it.name }) { "\"$it\"" }, position)
    }

    // ---- tokens --------------------------------------------------------------------------------------------------

    /** The index of the parenthesis closing the one at [open]. */
    protected fun closing(open: Int, limit: Int): Int {
        var depth = 0
        for (i in open until limit) {
            if (tokens[i].isSymbol("(")) depth++
            if (tokens[i].isSymbol(")")) {
                depth--
                if (depth == 0) return i
            }
        }
        error("Missing ')'", tokens[open])
    }

    /** The spans between the top-level occurrences of the [separator] word or symbol in [from] until [to]. */
    protected fun split(from: Int, to: Int, separator: String, word: Boolean): List<Span> {
        val spans = ArrayList<Span>()
        var depth = 0
        var cases = 0
        var start = from
        var between = false
        for (i in from until to) {
            val t = tokens[i]
            if (t.isSymbol("(")) depth++
            if (t.isSymbol(")")) depth--
            if (depth != 0 || isColumnOfTable(i)) continue
            if (word) {
                // not within a CASE … END, nor the AND of a BETWEEN
                if (t.isWord("CASE")) cases++
                if (t.isWord("END") && cases > 0) cases--
                if (cases > 0) continue
                if (separator == "AND" && t.isWord("BETWEEN")) between = true
            }
            val isSeparator = if (word) t.isWord(separator) else t.isSymbol(separator)
            if (isSeparator) {
                if (between) {
                    between = false
                    continue
                }
                spans.add(Span(start, i))
                start = i + 1
            }
        }
        spans.add(Span(start, to))
        return spans
    }

    /** The source text of the [span], its blanks collapsed. */
    protected fun source(span: Span): String {
        val from = tokens[span.start].position
        val last = tokens[span.end - 1]
        return query.substring(from, last.position + last.text.length).replace(Regex("\\s+"), " ")
    }

    private fun isAggregateCall(i: Int, limit: Int): Boolean {
        val t = tokens[i]
        if (t.type != SqlTokenType.WORD || i + 1 >= limit || !tokens[i + 1].isSymbol("(")) return false
        val name = t.value.uppercase()
        if (name !in AGGREGATES) return false
        if (name in ROW_FUNCTIONS_TOO) {
            val close = closing(i + 1, limit)
            return split(i + 2, close, ",", false).size == 1
        }
        return true
    }

    /** Whether the [span] calls an aggregate function. */
    protected fun hasAggregate(span: Span): Boolean = (span.start until span.end).any { isAggregateCall(it, span.end) }

    // ---- normalized tokens (GROUP BY expressions recognized in the SELECT) --------------------------------------------

    private fun norm(rel: Relation, i: Int, limit: Int): Pair<String, Int> {
        val t = tokens[i]
        val named = t.type == SqlTokenType.WORD || t.type == SqlTokenType.QUOTED
        if (named && i + 2 < limit && tokens[i + 1].isSymbol(".") && (tokens[i + 2].type == SqlTokenType.WORD || tokens[i + 2].type == SqlTokenType.QUOTED)) {
            val name = tokens[i + 2].value
            return ("c:" + (resolveQuietly(rel, t.value, name) ?: "?${t.value}.$name".lowercase())) to i + 3
        }
        if (t.type == SqlTokenType.WORD) {
            val upper = t.value.uppercase()
            if (i + 1 < limit && tokens[i + 1].isSymbol("(") && upper !in KEYWORDS) return "f:${FUNCTION_ALIASES[upper] ?: upper}" to i + 1
            if (upper in KEYWORDS) return "k:$upper" to i + 1
        }
        if (named) return ("c:" + (resolveQuietly(rel, null, t.value) ?: "?${t.value.lowercase()}")) to i + 1
        return when (t.type) {
            SqlTokenType.STRING -> "s:${t.value}"
            SqlTokenType.NUMBER -> "n:${t.text.toDoubleOrNull() ?: t.text}"
            else -> "y:${SYMBOL_NORMS[t.text] ?: t.text}"
        } to i + 1
    }

    protected fun norms(rel: Relation, span: Span): List<String> {
        val list = ArrayList<String>()
        var i = span.start
        while (i < span.end) {
            val (n, next) = norm(rel, i, span.end)
            list.add(n)
            i = next
        }
        return list
    }

    /** Whether the [span] is one operand: a column, a call, a parenthesis or a CASE. */
    protected fun isAtomic(span: Span): Boolean {
        val n = span.end - span.start
        if (n == 1) return true
        val first = tokens[span.start]
        if (n == 3 && tokens[span.start + 1].isSymbol(".")) return true
        if (first.type == SqlTokenType.WORD && !first.isWord("NOT") && tokens[span.start + 1].isSymbol("(")) return closing(span.start + 1, span.end) == span.end - 1
        if (first.isSymbol("(")) return closing(span.start, span.end) == span.end - 1
        // the END of the first CASE is the last word
        var cases = 0
        if (first.isWord("CASE")) for (k in span.start until span.end) {
            if (tokens[k].isWord("CASE")) cases++
            if (tokens[k].isWord("END") && --cases == 0) return k == span.end - 1
        }
        return false
    }

    /** The end of the GROUP BY [key] if its expression is at [i] (before [limit]), else -1. */
    private fun matchKey(rel: Relation, key: GroupKey, i: Int, limit: Int): Int {
        var j = i
        for (k in key.norms) {
            if (j >= limit) return -1
            val (n, next) = norm(rel, j, limit)
            if (n != k) return -1
            j = next
        }
        return j
    }

    // ---- translation -----------------------------------------------------------------------------------------------

    private class Emitter {
        val text = StringBuilder()
        val marks = ArrayList<IntArray>()
        var pieces = 0
        var first: String? = null
        var references = 0

        fun emit(s: String, position: Int, column: String? = null) {
            if (text.isNotEmpty()) text.append(' ')
            marks.add(intArrayOf(text.length, position))
            text.append(s)
            if (pieces == 0) first = column
            pieces++
            if (column != null) references++
        }
    }

    /**
     * The [span] in MOLAP's expression language, in the context [ctx]: as a condition of rows if it is a [condition], as a value whose
     * conditions follow SQL's logic (null where unknown) if [logical].
     */
    protected fun translate(span: Span, ctx: Ctx, condition: Boolean = false, logical: Boolean = false): Translated {
        val e = Emitter()
        val within = inCondition
        val timesWithin = times
        inCondition = condition || logical
        try {
            times = timeOperands(span, ctx)
            if (logical) operand(span, ctx, e, span)
            else if (condition) truth(span.start, span.end, ctx, e, span, negate = false, definite = false)
            else emit(span.start, span.end, ctx, e, span)
        } finally {
            inCondition = within
            times = timesWithin
        }
        val text = e.text.toString()
        try {
            checkConditions(ExpressionParser.parse(text), span, ctx)
        } catch (p: ParseException) {
            val mark = e.marks.lastOrNull { it[0] <= p.position }
            val message = p.message?.substringBefore(" (at position") ?: "Invalid expression"
            error("$message in ${ctx.clause}", mark?.get(1) ?: tokens[span.start].position)
        }
        return Translated(text, if (e.pieces == 1) e.first else null, e.references)
    }

    private fun bracket(column: String, position: Int): String {
        if (']' in column) error("A column whose name has ']' cannot be used in an expression: '$column'", position)
        return "[$column]"
    }

    private fun emitColumn(ctx: Ctx, qualifier: String?, name: String, position: Int, e: Emitter) {
        val agg = ctx.agg
        val actual = resolve(ctx.rel, qualifier, name, position)
        if (agg == null) {
            val column = actual ?: (if (qualifier == null) ctx.aliases[name.lowercase()] else null) ?: unknownColumn(ctx.rel, qualifier, name, position)
            e.emit(bracket(column, position), position, column)
            return
        }
        if (actual != null && agg.keys.any { it.simple && it.column == actual }) {
            e.emit(bracket(actual, position), position, actual)
            return
        }
        val alias = if (qualifier == null) ctx.aliases[name.lowercase()] else null
        if (alias != null) {
            e.emit(bracket(alias, position), position, alias)
            return
        }
        if (actual != null) error("Column '${qualifier?.let { "$it." } ?: ""}$name' must be in the GROUP BY or in an aggregate function", position)
        unknownColumn(ctx.rel, qualifier, name, position)
    }

    private fun emit(from: Int, to: Int, ctx: Ctx, e: Emitter, whole: Span) {
        var i = from
        while (i < to) {
            val t = tokens[i]
            val agg = ctx.agg
            // a GROUP BY expression, as the column of its values
            val key = agg?.keys?.firstOrNull { k ->
                !k.simple && matchKey(ctx.rel, k, i, to).let { end -> end > 0 && (k.atomic || (i == whole.start && end == whole.end) || isApart(k.level, i, end, from, to)) }
            }
            val keyEnd = if (key == null) i else matchKey(ctx.rel, key, i, to)
            // the operand of a comparison of times of several classes, as one of the class they are compared as: not if the key is more than it
            val time = times[i]
            if (time != null && time.end <= to && keyEnd <= time.end) {
                val operand = Span(i, time.end)
                times.remove(i)
                e.emit("${timeFunction(time.type)}(", t.position)
                emit(operand.start, operand.end, ctx, e, operand)
                e.emit(")", t.position)
                times[i] = time
                i = time.end
                continue
            }
            if (key != null) {
                e.emit(bracket(key.column, t.position), t.position, key.column)
                i = keyEnd
                continue
            }
            val next = tokens.getOrNull(i + 1)
            val named = t.type == SqlTokenType.WORD || t.type == SqlTokenType.QUOTED
            if (named && next != null && next.isSymbol(".") && i + 2 < to) {
                val column = tokens[i + 2]
                if (column.type != SqlTokenType.WORD && column.type != SqlTokenType.QUOTED) error("Expected a column after '${t.value}.'", column)
                emitColumn(ctx, t.value, column.value, t.position, e)
                i += 3
                continue
            }
            when (t.type) {
                SqlTokenType.QUOTED -> {
                    emitColumn(ctx, null, t.value, t.position, e)
                    i++
                }
                SqlTokenType.STRING -> {
                    e.emit(stringLiteral(t.value), t.position)
                    i++
                }
                SqlTokenType.NUMBER -> {
                    e.emit(numberLiteral(t), t.position)
                    i++
                }
                SqlTokenType.SYMBOL -> {
                    when (t.text) {
                        "||" -> e.emit(ConcatExpression.SYMBOL.toString(), t.position)
                        "::" -> error("'::' is not supported: use CAST(x AS type)", t)
                        "." -> error("Unexpected '.'", t)
                        ";" -> error("Unexpected ';'", t)
                        "(" -> {
                            if (next != null && (next.isWord("SELECT") || next.isWord("WITH"))) error("Subqueries in expressions are not supported", next)
                            e.emit("(", t.position)
                        }
                        else -> e.emit(t.text, t.position)
                    }
                    i++
                }
                SqlTokenType.WORD -> i = word(i, to, ctx, e, whole)
                SqlTokenType.EOF -> return
            }
        }
    }

    private fun word(i: Int, to: Int, ctx: Ctx, e: Emitter, whole: Span): Int {
        val t = tokens[i]
        val upper = t.value.uppercase()
        val call = i + 1 < to && tokens[i + 1].isSymbol("(") && upper !in KEYWORDS
        if (call) {
            if (isAggregateCall(i, to)) return aggregate(i, to, ctx, e)
            val close = closing(i + 1, to)
            if (tokens.getOrNull(close + 1)?.isWord("OVER") == true) error("Window functions (OVER) are not supported", tokens[close + 1])
            when (upper) {
                "CAST", "TRY_CAST" -> return cast(i, close, ctx, e)
                "ROUND" -> {
                    // MOLAP's ROUND has no digits, and rounds halves up rather than away from zero
                    if (close > i + 2 && split(i + 2, close, ",", false).size <= 2) {
                        e.emit("ROUND_HALF_AWAY", t.position)
                        return i + 1
                    }
                }
                "SUBSTRING", "SUBSTR", "MID" -> {
                    // from 1 in SQL, from 0 in MOLAP's language
                    val args = split(i + 2, close, ",", false)
                    if (args.size == 2 || args.size == 3) {
                        e.emit("SUBSTRING(", t.position)
                        emit(args[0].start, args[0].end, ctx, e, args[0])
                        e.emit(", (", t.position)
                        emit(args[1].start, args[1].end, ctx, e, args[1])
                        e.emit(") - 1", t.position)
                        if (args.size == 3) {
                            e.emit(",", t.position)
                            emit(args[2].start, args[2].end, ctx, e, args[2])
                        }
                        e.emit(")", t.position)
                        return close + 1
                    }
                }
                "STRPOS", "INSTR", "POSITION" -> {
                    // from 1 in SQL (0 if not found), from 0 in MOLAP's language (-1 if not found)
                    val inWord = (i + 2 until close).firstOrNull { tokens[it].isWord("IN") && depthAt(i + 2, it) == 0 }
                    val args = if (inWord != null) listOf(Span(i + 2, inWord), Span(inWord + 1, close)).reversed() else split(i + 2, close, ",", false)
                    if (upper != "POSITION" || inWord != null) {
                        if (args.size != 2) error("$upper takes 2 arguments", t)
                        e.emit("(POSITION(", t.position)
                        emit(args[1].start, args[1].end, ctx, e, args[1])
                        e.emit(",", t.position)
                        emit(args[0].start, args[0].end, ctx, e, args[0])
                        e.emit(") + 1)", t.position)
                        return close + 1
                    }
                }
                "EXISTS" -> error("Subqueries in expressions are not supported", t)
            }
            val name = FUNCTION_ALIASES[upper] ?: upper
            if (!FunctionTable.hasFunction(name)) error("Unknown function '${t.value}'", t)
            e.emit(name, t.position)
            if (inCondition && close > i + 2) {
                val args = split(i + 2, close, ",", false)
                if (args.any { isCondition(it.start, it.end) }) {
                    listed(args, ctx, e, whole)
                    return close + 1
                }
            }
            return i + 1
        }
        if ((upper == "DATE" || upper == "TIMESTAMP") && tokens.getOrNull(i + 1)?.type == SqlTokenType.STRING && i + 1 < to) {
            if (instantOrNull(tokens[i + 1].value) == null) noTime(tokens[i + 1].value, t)
            e.emit("${timeFunction(if (upper == "DATE") LocalDate::class else LocalDateTime::class)}(${stringLiteral(tokens[i + 1].value)})", t.position)
            return i + 2
        }
        when (upper) {
            "INTERVAL" -> error("INTERVAL is not supported", t)
            "DISTINCT" -> error("DISTINCT is only allowed at the start of the SELECT or in COUNT(DISTINCT …)", t)
            "SIMILAR", "GLOB", "ESCAPE" -> error("${t.value.uppercase()} is not supported", t)
            "IS" -> if (tokens.getOrNull(i + 1)?.isWord("DISTINCT") == true || tokens.getOrNull(i + 2)?.isWord("DISTINCT") == true) {
                error("IS [NOT] DISTINCT FROM is not supported", t)
            }
        }
        if (upper == "CASE") return case(i, to, ctx, e, whole)
        if (upper == "NOT" && tokens.getOrNull(i + 1)?.isWord(setOf("IN", "BETWEEN", "LIKE", "ILIKE")) != true && tokens.getOrNull(i - 1)?.isWord("IS") != true) {
            // NOT of SQL is weaker than the comparisons (stronger in MOLAP's language): around its operand
            val end = operandOfNot(i + 1, to)
            e.emit("NOT (", t.position)
            emit(i + 1, end, ctx, e, whole)
            e.emit(")", t.position)
            return end
        }
        if (upper in KEYWORDS) {
            e.emit(upper, t.position)
            return i + 1
        }
        emitColumn(ctx, null, t.value, t.position, e)
        return i + 1
    }

    /** CAST(x AS type) to the functions of MOLAP's language that convert to the type. */
    private fun cast(i: Int, close: Int, ctx: Ctx, e: Emitter): Int {
        val t = tokens[i]
        val asIndex = (i + 2 until close).lastOrNull { k ->
            tokens[k].isWord("AS") && split(i + 2, k, ",", false).size == 1 && depthAt(i + 2, k) == 0
        } ?: error("Expected CAST(expression AS type)", t)
        val type = (asIndex + 1 until close).joinToString(" ") { tokens[it].text }.uppercase().substringBefore("(").trim()
        val inner = Span(i + 2, asIndex)
        fun value() = if (inCondition) operand(inner, ctx, e, inner) else emit(inner.start, inner.end, ctx, e, inner)
        when (type) {
            "DOUBLE", "FLOAT", "REAL", "DECIMAL", "NUMERIC", "FLOAT8", "FLOAT4", "DOUBLE PRECISION" -> {
                e.emit("TO_NUMBER((", t.position); value(); e.emit("))", t.position)
            }
            "VARCHAR", "TEXT", "STRING", "CHAR" -> {
                // CONCAT of a null is empty: null kept null
                e.emit("CASE WHEN (", t.position); value(); e.emit(") IS NOT NULL THEN CONCAT((", t.position); value(); e.emit(")) END", t.position)
            }
            "DATE" -> { e.emit("TO_DATE((", t.position); value(); e.emit("))", t.position) }
            "TIMESTAMP", "DATETIME" -> { e.emit("TO_DATETIME((", t.position); value(); e.emit("))", t.position) }
            else -> error("CAST to $type is not supported (DOUBLE, VARCHAR, DATE, TIMESTAMP)", tokens[asIndex + 1])
        }
        return close + 1
    }

    /**
     * The condition from [from] until [to] as one that is true where it is true in SQL (with its logic of three values:
     * null OR true is true, NOT null is null), false or null elsewhere ([negate]: true where it is false in SQL); never
     * null if [definite]. MOLAP's AND and OR are null where their left operand is null, its NOT null of null: the
     * conditions joined by OR and those under a NOT are made definite, `(c) IS NOT NULL AND (c)`, evaluated twice.
     */
    private fun truth(from: Int, to: Int, ctx: Ctx, e: Emitter, whole: Span, negate: Boolean, definite: Boolean) {
        val within = inCondition
        inCondition = true
        try {
            if (from >= to) error("Missing condition", tokens[from])
            if (isKey(from, to, ctx)) tested(from, to, negate, ctx, e, Span(from, to))
            else if (!compositeTruth(from, to, ctx, e, whole, negate, definite)) simpleTruth(from, to, ctx, e, whole, negate, definite)
        } finally {
            inCondition = within
        }
    }

    /** Whether a condition is being translated: then the conditions within its values follow SQL's logic too. */
    private var inCondition = false

    /** Whether [from] until [to] is an expression of the GROUP BY: the column of its values, not taken apart. */
    private fun isKey(from: Int, to: Int, ctx: Ctx): Boolean = ctx.agg?.keys?.any { !it.simple && matchKey(ctx.rel, it, from, to) == to } == true

    /** What [truth] does with a condition made of others: by AND, OR, NOT, parentheses, IS NULL, BETWEEN or IN; false if it is none. */
    private fun compositeTruth(from: Int, to: Int, ctx: Ctx, e: Emitter, whole: Span, negate: Boolean, definite: Boolean): Boolean {
        val first = tokens[from]
        val ors = split(from, to, "OR", true)
        val ands = if (ors.size > 1) ors else split(from, to, "AND", true)
        if (ands.size > 1) {
            val or = (ors.size > 1) != negate
            e.emit("(", first.position)
            for ((k, part) in ands.withIndex()) {
                if (k > 0) e.emit(if (or) "OR" else "AND", tokens[part.start - 1].position)
                e.emit("(", tokens[part.start].position)
                truth(part.start, part.end, ctx, e, whole, negate, definite || or)
                e.emit(")", tokens[part.start].position)
            }
            e.emit(")", first.position)
            return true
        }
        if (isNot(from)) {
            truth(from + 1, to, ctx, e, whole, !negate, definite)
            return true
        }
        if (isBracketed(from, to)) {
            truth(from + 1, to - 1, ctx, e, whole, negate, definite)
            return true
        }
        val nullTest = nullTestAt(from, to)
        if (nullTest > from && isCondition(from, nullTest)) {
            e.emit("( (", first.position)
            logic(from, nullTest, ctx, e, whole)
            e.emit(if (tokens[nullTest + 1].isWord("NULL") != negate) ") IS NULL )" else ") IS NOT NULL )", tokens[nullTest].position)
            return true
        }
        // the value of a column, a CASE or a function
        if (!isCondition(from, to)) {
            checkColumn(from, to, ctx)
            tested(from, to, negate, ctx, e, whole)
            return true
        }
        val operands = operandsOf(from, to) ?: return false
        if (operands.any { isIntricate(it) }) {
            e.emit(if (negate) "$IS_FALSE(" else "$IS_TRUE(", first.position)
            logic(from, to, ctx, e, whole)
            e.emit(")", first.position)
            return true
        }
        val word = operatorAt(from, to)
        if (word <= from) return false
        val left = operands[0]
        val isFalse = negate != tokens[word - 1].isWord("NOT")
        if (tokens[word].isWord("BETWEEN")) {
            // two comparisons, as one of them can be false where the other is null
            val (low, high) = operands.drop(1)
            val isOfNumbers = hasNumbersOnly(from, to, ctx)
            if (isLiteral(low) && isLiteral(high) || !isFalse && isOfNumbers) return false
            if (!isOfNumbers) {
                e.emit(if (negate) "$IS_FALSE(" else "$IS_TRUE(", first.position)
                logic(from, to, ctx, e, whole)
                e.emit(")", first.position)
                return true
            }
            e.emit("(", first.position)
            compared(left, ">=", low, isFalse, ctx, e, whole)
            e.emit(if (isFalse) "OR" else "AND", tokens[word].position)
            compared(left, "<=", high, isFalse, ctx, e, whole)
            e.emit(")", first.position)
            return true
        }
        if (!isFalse || operands.drop(1).all { isLiteral(it) }) return false
        // not in a list with a null: never true
        e.emit("(", first.position)
        notNull(operands, ctx, e, whole)
        e.emit(if (negate) "NOT (" else "(", first.position)
        emit(from, to, ctx, e, whole)
        e.emit("))", first.position)
        return true
    }

    /** What [truth] does with a comparison, IN, LIKE or BETWEEN of plain operands. */
    private fun simpleTruth(from: Int, to: Int, ctx: Ctx, e: Emitter, whole: Span, negate: Boolean, definite: Boolean) {
        val first = tokens[from]
        fun atom() {
            e.emit("(", first.position)
            emit(from, to, ctx, e, whole)
            e.emit(")", first.position)
        }
        // the operands that may be null, tested first: MOLAP compares nulls (null = null is true, null <> 'a' too), SQL does not
        val (operands, complete) = nullableOperands(from, to)
        // a number compared with a null is null in MOLAP too: no test needed where a null is as good as false, unless it is
        // compared with a text, or with what may be one
        val guards = if (negate || definite || ctx.agg != null || !hasNumbersOnly(from, to, ctx)) operands else operands.filter { !isNumericColumn(it, ctx) }
        if (guards.isEmpty() && !negate && !definite) {
            atom()
            return
        }
        e.emit("(", first.position)
        notNull(guards, ctx, e, whole)
        if (!complete && (negate || definite)) {
            atom()
            e.emit("IS NOT NULL AND", first.position)
        }
        if (negate) e.emit("NOT", first.position)
        atom()
        e.emit(")", first.position)
    }

    /** The value from [from] until [to] as a condition: whether it is true (false if [negate]), never null. */
    private fun tested(from: Int, to: Int, negate: Boolean, ctx: Ctx, e: Emitter, whole: Span) {
        e.emit(if (negate) "$IS_FALSE(" else "$IS_TRUE(", tokens[from].position)
        emit(from, to, ctx, e, whole)
        e.emit(")", tokens[from].position)
    }

    /**
     * The condition from [from] until [to] as a value, true, false or null as in SQL, by the functions of its logic: each operand is
     * written once, so that conditions within conditions do not grow.
     */
    private fun logic(from: Int, to: Int, ctx: Ctx, e: Emitter, whole: Span) {
        if (from >= to) error("Missing condition", tokens[from])
        val position = tokens[from].position
        fun call(name: String, operands: List<Span>, last: String? = null) {
            e.emit(LOGIC + name, position)
            listed(operands, ctx, e, whole, last)
        }
        if (isKey(from, to, ctx)) return emit(from, to, ctx, e, Span(from, to))
        if (isBracketed(from, to)) return logic(from + 1, to - 1, ctx, e, whole)
        val ors = split(from, to, "OR", true)
        if (ors.size > 1) return call("OR", ors)
        val ands = split(from, to, "AND", true)
        if (ands.size > 1) return call("AND", ands)
        if (isNot(from)) return call("NOT", listOf(Span(from + 1, to)))
        val nullTest = nullTestAt(from, to)
        if (nullTest > from) {
            e.emit("( (", position)
            operand(Span(from, nullTest), ctx, e, whole)
            e.emit(if (tokens[nullTest + 1].isWord("NULL")) ") IS NULL )" else ") IS NOT NULL )", tokens[nullTest].position)
            return
        }
        val operands = if (isCondition(from, to)) operandsOf(from, to) else null
        if (operands == null) {
            e.emit("(", position)
            emit(from, to, ctx, e, whole)
            e.emit(")", position)
            return
        }
        // numbers compared give null for a null in MOLAP too, on whole columns; also those of a list or bounds without nulls
        val isPlain = operands.none { isIntricate(it) } && ctx.agg == null && hasNumbersOnly(from, to, ctx)
        val word = operatorAt(from, to)
        if (isPlain && (word < 0 || operands.drop(1).all { isLiteral(it) })) {
            e.emit("(", position)
            emit(from, to, ctx, e, whole)
            e.emit(")", position)
            return
        }
        if (word < 0) return call("COMPARE", operands, tokens[operands[0].end].text.let { if (it == "==") "=" else if (it == "!=") "<>" else it })
        val name = if (tokens[word].isWord("BETWEEN")) "BETWEEN" else "IN"
        if (!tokens[word - 1].isWord("NOT")) return call(name, operands)
        e.emit("${LOGIC}NOT(", position)
        call(name, operands)
        e.emit(")", position)
    }

    /** The [spans] in parentheses, separated by commas, the conditions among them as SQL takes them; the text [last] after them. */
    private fun listed(spans: List<Span>, ctx: Ctx, e: Emitter, whole: Span, last: String? = null) {
        for ((k, span) in spans.withIndex()) {
            e.emit(if (k == 0) "(" else ",", tokens[span.start].position)
            operand(span, ctx, e, whole)
        }
        e.emit(if (last != null) ", '$last' )" else ")", tokens[spans[0].start].position)
    }

    /** The value of the operand [span]: of a condition true, false or null. */
    private fun operand(span: Span, ctx: Ctx, e: Emitter, whole: Span) {
        if (isCondition(span.start, span.end)) logic(span.start, span.end, ctx, e, whole) else emit(span.start, span.end, ctx, e, whole)
    }

    /** The value of a THEN or ELSE: of a condition as SQL takes it if the CASE is part of one. */
    private fun branch(span: Span, ctx: Ctx, e: Emitter, whole: Span) =
        if (inCondition) operand(span, ctx, e, whole) else emit(span.start, span.end, ctx, e, whole)

    /**
     * The operands of the comparison, BETWEEN (the value and its bounds) or IN (the value and the items) from [from] until [to]; null if
     * it is none of these, or not only one.
     */
    private fun operandsOf(from: Int, to: Int): List<Span>? {
        // a comparison binds less than the others: `a IN (1, 2) = b` compares
        val comparison = topLevel(from, to) { it.isComparison() }
        val sign = if (comparison >= 0) comparison else topLevel(from, to) { it.isWord(OPERATORS) }
        if (sign <= from || sign >= to - 1) return null
        val left = Span(from, if (tokens[sign - 1].isWord("NOT")) sign - 1 else sign)
        if (left.start == left.end) return null
        val t = tokens[sign]
        val spans = when {
            t.isComparison() -> listOf(left, Span(sign + 1, to))
            t.isWord("BETWEEN") -> {
                val and = topLevel(sign + 1, to) { it.isWord("AND") }
                if (and < 0) return null
                listOf(left, Span(sign + 1, and), Span(and + 1, to))
            }
            t.isWord("IN") && tokens[sign + 1].isSymbol("(") && closing(sign + 1, to) == to - 1 && sign + 2 < to - 1 &&
                !tokens[sign + 2].isWord("SELECT") && !tokens[sign + 2].isWord("WITH") -> listOf(left) + split(sign + 2, to - 1, ",", false)
            else -> return null
        }
        if (spans.any { it.start >= it.end }) return null
        // a = b = c, and the like: left to the parser
        if (!t.isWord("IN") && spans.drop(1).any { s -> topLevel(s.start, s.end) { it.isComparison() || (!t.isComparison() && it.isWord(OPERATORS)) } >= 0 }) return null
        return spans
    }

    // ---- times of several classes ----------------------------------------------------------------------------------

    /** The operands of the span being translated that are to be compared as times of another class, by their first token. */
    private var times = HashMap<Int, TimeOperand>()

    /** Whether the query makes dates or times of others. */
    private val namesTimes: Boolean by lazy { tokens.any { it.isWord(TIME_WORDS) } }

    private fun noTime(text: String, token: SqlToken): Nothing = error("'$text' is not a date or time", token)

    /**
     * The operands of the comparisons, BETWEEN, IN, CASE … WHEN, GREATEST and LEAST in the [span], at any depth, that are dates, times or texts of several
     * classes, as an instant and a TIMESTAMP '…': values of two classes have no order and are never equal, so they are compared as
     * values of one ([commonTime]). Fails at a text that is no time.
     */
    private fun timeOperands(span: Span, ctx: Ctx): HashMap<Int, TimeOperand> {
        val found = HashMap<Int, TimeOperand>()
        // most queries have none: nothing more to do for them
        if (!ctx.hasTimes && !namesTimes) return found
        times = found
        var k = span.start - 1
        while (++k < span.end) {
            // the argument of an aggregation is translated on its own, with the columns of the rows
            if (isAggregateCall(k, span.end)) k = closing(k + 1, span.end)
            val operands = comparedAt(k, span) ?: continue
            if (operands.any { it.start >= it.end }) continue
            val classes = operands.map { classesOf(it, ctx) }
            if (classes.none { c -> c.any { it in TIME_CLASSES } }) continue
            // a column of no one type may have the texts of an IN or CASE themselves
            val isOpen = !tokens[k].isWord("BETWEEN") && classes[0].any { RangeOrder.isOpen(it) }
            val texts = operands.indices.map { if (classes[it] == setOf(String::class)) textOf(operands[it]) else null }
            // texts as written, those of a column may have a time of the day
            val hasTimes = operands.indices.any { String::class in classes[it] && hasTimeOfDay(texts[it]) }
            val type = commonTime(classes.flatten().toSet(), hasTimes) ?: continue
            for ((n, operand) in operands.withIndex()) {
                val text = texts[n]
                if (text != null && isOpen) continue
                if (text != null && instantOrNull(text) == null) noTime(text, tokens[unbracketed(operand).start])
                // compares them itself, and gives the first as it is
                if (tokens[k].isWord("NULLIF")) continue
                val isOther = classes[n].any { it != type && (it in TIME_CLASSES || it == String::class || RangeOrder.isOpen(it)) }
                if (isOther && operand.start !in found) found[operand.start] = TimeOperand(operand.end, type)
            }
        }
        return found
    }

    /** The values that the comparison, BETWEEN, IN, `CASE x`, GREATEST or LEAST at the token [k] of the [span] compares; null if there is none. */
    private fun comparedAt(k: Int, span: Span): List<Span>? {
        val t = tokens[k]
        if (isColumnOfTable(k)) return null
        if (t.isComparison()) return listOf(Span(operandStart(k, span.start), k), Span(k + 1, operandEnd(k + 1, span.end)))
        if (t.isWord("CASE")) {
            val whens = ArrayList<Int>()
            var inner = 0
            for (i in k + 1 until span.end) if (!isColumnOfTable(i)) when {
                tokens[i].isSymbol("(") || tokens[i].isWord("CASE") -> inner++
                inner > 0 -> if (tokens[i].isSymbol(")") || tokens[i].isWord("END")) inner--
                tokens[i].isWord("END") -> break
                tokens[i].isWord("WHEN") -> whens.add(i)
            }
            // without a value after the CASE its conditions are comparisons of their own
            if (whens.isEmpty() || whens[0] == k + 1) return null
            return listOf(Span(k + 1, whens[0])) + whens.map { Span(it + 1, operandEnd(it + 1, span.end)) }
        }
        if (t.isWord(setOf("GREATEST", "LEAST", "NULLIF")) && k + 1 < span.end && tokens[k + 1].isSymbol("(")) return split(k + 2, closing(k + 1, span.end), ",", false)
        if (!t.isWord(setOf("BETWEEN", "IN"))) return null
        val value = Span(operandStart(k, span.start), if (k > span.start && tokens[k - 1].isWord("NOT")) k - 1 else k)
        if (t.isWord("BETWEEN")) {
            val and = topLevel(k + 1, span.end) { it.isWord("AND") }
            return if (and < 0) null else listOf(value, Span(k + 1, and), Span(and + 1, operandEnd(and + 1, span.end)))
        }
        if (k + 2 >= span.end || !tokens[k + 1].isSymbol("(") || tokens[k + 2].isWord(setOf("SELECT", "WITH"))) return null
        return listOf(value) + split(k + 2, closing(k + 1, span.end), ",", false)
    }

    /** Where the operand starts that ends before [k], not before [from]. */
    private fun operandStart(k: Int, from: Int): Int {
        var inner = 0
        var i = if (k > from && tokens[k - 1].isWord("NOT")) k - 2 else k - 1
        while (i >= from) {
            val t = tokens[i]
            if (!isColumnOfTable(i)) when {
                t.isSymbol(")") || t.isWord("END") -> inner++
                inner > 0 -> if (t.isSymbol("(") || t.isWord("CASE")) inner--
                t.isSymbol("(") || t.isWord("CASE") || endsOperand(t) -> return i + 1
            }
            i--
        }
        return from
    }

    /** Where the operand ends that starts at [k], not after [to]. */
    private fun operandEnd(k: Int, to: Int): Int {
        var inner = 0
        for (i in k until to) {
            val t = tokens[i]
            if (!isColumnOfTable(i)) when {
                t.isSymbol("(") || t.isWord("CASE") -> inner++
                inner > 0 -> if (t.isSymbol(")") || t.isWord("END")) inner--
                t.isSymbol(")") || t.isWord("END") || endsOperand(t) -> return i
            }
        }
        return to
    }

    private fun endsOperand(t: SqlToken): Boolean = t.isSymbol(",") || t.isComparison() || t.isWord(AROUND_OPERANDS)

    /** The text that the [span] is, if a literal. */
    private fun textOf(span: Span): String? = unbracketed(span).let { if (it.end - it.start == 1 && tokens[it.start].type == SqlTokenType.STRING) tokens[it.start].value else null }

    /**
     * The classes of the values of the operand [span]: more than one only if of dates and times, as of COALESCE(at, day); none if it has
     * none, as NULL, or is not valid, which the translation then says.
     */
    private fun classesOf(span: Span, ctx: Ctx): Set<KClass<*>> = try {
        val inner = unbracketed(span)
        val literal = if (inner.end - inner.start == 1) tokens[inner.start].type else null
        when {
            literal == SqlTokenType.STRING -> setOf(String::class)
            literal == SqlTokenType.NUMBER -> setOf(Number::class)
            isCondition(inner.start, inner.end) -> setOf(Boolean::class)
            else -> {
                val e = Emitter()
                emit(inner.start, inner.end, ctx, e, inner)
                val column = e.first?.takeIf { e.pieces == 1 }
                if (column != null) setOf(ctx.typeOf(column))
                else classesOf(ExpressionParser.parse(e.text.toString()), schemaOf(ctx))
            }
        }
    } catch (e: IllegalArgumentException) {
        emptySet()
    }

    private fun schemaOf(ctx: Ctx) = object : Schema {
        override fun getColumnType(field: String): KClass<*> = ctx.typeOf(field)
    }

    /** The class of the values of the expression [text], translated in the context [ctx]; null if it is NULL. */
    protected fun typeOf(text: String, ctx: Ctx): KClass<*>? = TypeLib.valueType(ExpressionParser.parse(text), schemaOf(ctx))

    /** The sides of the equality [span], if it is one of two values. */
    protected fun equalSides(span: Span): List<Span>? =
        if (levelOf(span) != 1) null else operandsOf(span.start, span.end)?.takeIf { it.size == 2 && tokens[it[0].end].isSymbol("=") }

    /** `(x) IS NOT NULL AND` for each of the [spans] that is not a literal. */
    private fun notNull(spans: List<Span>, ctx: Ctx, e: Emitter, whole: Span) {
        for (s in spans) if (!isLiteral(s)) {
            e.emit("(", tokens[s.start].position)
            emit(s.start, s.end, ctx, e, whole)
            e.emit(") IS NOT NULL AND", tokens[s.start].position)
        }
    }

    /** The comparison of [left] with [right], false where either is null; its contrary if [negate]. */
    private fun compared(left: Span, operator: String, right: Span, negate: Boolean, ctx: Ctx, e: Emitter, whole: Span) {
        val position = tokens[left.start].position
        e.emit("(", position)
        notNull(listOf(left, right), ctx, e, whole)
        e.emit(if (negate) "NOT ((" else "((", position)
        emit(left.start, left.end, ctx, e, whole)
        e.emit(") $operator (", tokens[right.start].position)
        emit(right.start, right.end, ctx, e, whole)
        e.emit(")))", position)
    }

    /** Whether the token [k] is the name of a column after that of its table, which may be a word as END. */
    private fun isColumnOfTable(k: Int): Boolean = k > 0 && tokens[k - 1].isSymbol(".")

    /** The first of the tokens in [from] until [to], outside parentheses and CASE, that [test] takes; -1 if none. */
    private inline fun topLevel(from: Int, to: Int, test: (SqlToken) -> Boolean): Int {
        var depth = 0
        var cases = 0
        for (k in from until to) {
            val t = tokens[k]
            if (t.isSymbol("(")) depth++
            if (t.isSymbol(")")) depth--
            if (depth != 0 || isColumnOfTable(k)) continue
            if (t.isWord("CASE")) cases++
            if (t.isWord("END") && cases > 0) cases--
            if (cases == 0 && test(t)) return k
        }
        return -1
    }

    /** Where the IN or BETWEEN of the condition is; -1 if it has none, or a comparison before. */
    private fun operatorAt(from: Int, to: Int): Int {
        if (topLevel(from, to) { it.isComparison() } >= 0) return -1
        val k = topLevel(from, to) { it.isWord(OPERATORS) }
        return if (k >= 0 && tokens[k].isWord(setOf("IN", "BETWEEN"))) k else -1
    }

    /** Where the `IS [NOT] NULL` is that the condition ends with; -1 if it does not. */
    private fun nullTestAt(from: Int, to: Int): Int {
        if (to - from < 3 || !tokens[to - 1].isWord("NULL")) return -1
        val k = if (tokens[to - 2].isWord("NOT")) to - 3 else to - 2
        return if (k > from && tokens[k].isWord("IS")) k else -1
    }

    /** Whether a NOT at [from] is that of a condition, not that of NOT IN. */
    private fun isNot(from: Int): Boolean = tokens[from].isWord("NOT") && tokens.getOrNull(from + 1)?.isWord(setOf("IN", "BETWEEN", "LIKE", "ILIKE")) != true

    private fun isBracketed(from: Int, to: Int): Boolean = from < to && tokens[from].isSymbol("(") && closing(from, to) == to - 1

    /** The [span] without the parentheses around it. */
    protected fun unbracketed(span: Span): Span = if (isBracketed(span.start, span.end) && span.end - span.start > 2) unbracketed(Span(span.start + 1, span.end - 1)) else span

    /** How strongly the operators of the [span] bind: 0 for AND, OR and NOT, 1 for comparisons, 2 for ||, 3 for others. */
    protected fun levelOf(span: Span): Int = when {
        // not the NOT of IS NOT NULL or NOT IN
        isNot(span.start) || topLevel(span.start, span.end) { it.isWord(setOf("AND", "OR")) } >= 0 -> 0
        topLevel(span.start, span.end) { it.isComparison() || it.isWord(OPERATORS) } >= 0 -> 1
        topLevel(span.start, span.end) { it.isSymbol("||") } >= 0 -> 2
        else -> 3
    }

    /** Whether what is from [i] until [end], its operators binding as the [level] says, is an operand of its own within [from] until [to]. */
    private fun isApart(level: Int, i: Int, end: Int, from: Int, to: Int): Boolean {
        fun ends(t: SqlToken, words: Set<String>, isBefore: Boolean) = t.isSymbol(if (isBefore) "(" else ")") || t.isSymbol(",") || (level >= 2 && t.isComparison()) ||
            t.isWord(words) || (level >= 1 && t.isWord(setOf("AND", "OR"))) || (level >= 2 && t.isWord(OPERATORS)) || (level == 3 && t.isSymbol("||")) ||
            // the start of a chain, which is taken from the left
            (!isBefore && ((level == 2 && t.isSymbol("||")) || (level == 3 && (t.isSymbol("+") || t.isSymbol("-")))))
        return (i == from || ends(tokens[i - 1], if (level >= 1) setOf("WHEN", "THEN", "ELSE", "NOT", "CASE") else setOf("WHEN", "THEN", "ELSE", "CASE"), true)) &&
            (end == to || ends(tokens[end], if (level >= 2) setOf("WHEN", "THEN", "ELSE", "END", "NOT") else setOf("WHEN", "THEN", "ELSE", "END"), false))
    }

    /** Whether [from] until [to] is a condition by its operators: a comparison, IN, AND, NOT and so on. */
    private fun isCondition(from: Int, to: Int): Boolean {
        if (isBracketed(from, to)) return isCondition(from + 1, to - 1)
        return topLevel(from, to) { it.isComparison() || it.isWord(setOf("AND", "OR", "NOT")) || it.isWord(OPERATORS) } >= 0
    }

    /** Whether the operand [span] is a condition, or has some within each other three times: then written once only. */
    private fun isIntricate(span: Span): Boolean {
        if (isCondition(span.start, span.end)) return true
        val levels = ArrayList<Boolean>()
        for (k in span.start until span.end) {
            val t = tokens[k]
            when {
                t.isSymbol("(") -> levels.add(false)
                t.isWord("CASE") -> levels.add(true)
                t.isSymbol(")") || t.isWord("END") -> levels.removeLastOrNull()
                levels.isNotEmpty() && !levels.last() && (t.isComparison() || t.isWord(OPERATORS)) -> levels[levels.size - 1] = true
            }
            if (levels.size >= 3 && levels.count { it } >= 3) return true
        }
        return false
    }

    private fun SqlToken.isComparison(): Boolean = type == SqlTokenType.SYMBOL && text in COMPARISONS

    /** Fails if the condition from [from] until [to] is a column that is neither of booleans nor of numbers. */
    private fun checkColumn(from: Int, to: Int, ctx: Ctx) {
        val column = when {
            to - from == 1 && tokens[from].type == SqlTokenType.QUOTED -> resolveQuietly(ctx.rel, null, tokens[from].value)
            to - from == 1 && tokens[from].type == SqlTokenType.WORD && tokens[from].value.uppercase() !in KEYWORDS -> resolveQuietly(ctx.rel, null, tokens[from].value)
            to - from == 3 && tokens[from + 1].isSymbol(".") -> resolveQuietly(ctx.rel, tokens[from].value, tokens[from + 2].value)
            else -> null
        } ?: return
        // of groups the name of an item, if it is no key
        if (ctx.agg != null && ctx.agg.keys.none { it.simple && it.column == column }) return
        val type = ctx.rel.frame.getColumnClass(column)
        // a column of only nulls has no class of its own
        if (!isTruthClass(type) && ctx.rel.frame.readValues(column).any { it != null }) noCondition(type, tokens[from])
    }

    /** Fails if a value taken as a condition in the [expression] translated from the [span] is neither a boolean nor a number. */
    private fun checkConditions(expression: Expression, span: Span, ctx: Ctx) {
        val frame = ctx.agg?.source ?: ctx.rel.frame
        val names = ctx.agg?.keys?.mapTo(HashSet()) { it.column } ?: frame.columns().toSet()
        val schema = object : Schema {
            override fun getColumnType(field: String): KClass<*> = if (field in names) frame.getColumnClass(field) else Any::class
        }
        expression.visit(object : ExpressionVisitor {
            override fun visitExpression(expression: Expression) {
                if (expression !is FunctionExpression || (expression.name != IS_TRUE && expression.name != IS_FALSE)) return
                val value = expression.param(0)
                if (value is ColumnExpression) return
                val type = try { value.getType(schema) } catch (e: IllegalArgumentException) { return }
                if (!isTruthClass(type)) noCondition(type, tokens[span.start])
            }
        })
    }

    private fun isTruthClass(type: KClass<*>): Boolean = type in NUMBERS || type == Boolean::class || RangeOrder.isOpen(type) || type == Nothing::class

    private fun noCondition(type: KClass<*>, token: SqlToken): Nothing = error("A condition is true or false, not a ${type.simpleName}", token)

    /**
     * The operands of the comparison (=, <>, <, >, <=, >=), IN, LIKE or BETWEEN of the condition from [from] until [to]
     * that are not literals, and whether they are all its operands (true for a comparison; for the others if what
     * follows the word has only literals).
     */
    private fun nullableOperands(from: Int, to: Int): Pair<List<Span>, Boolean> {
        var depth = 0
        var cases = 0
        for (k in from until to) {
            val t = tokens[k]
            if (t.isSymbol("(")) depth++
            if (t.isSymbol(")")) depth--
            if (depth != 0 || isColumnOfTable(k)) continue
            if (t.isWord("CASE")) cases++
            if (t.isWord("END") && cases > 0) cases--
            if (cases > 0) continue
            if (t.type == SqlTokenType.SYMBOL && t.text in COMPARISONS) {
                if (k == from || k == to - 1) return emptyList<Span>() to false
                return listOf(Span(from, k), Span(k + 1, to)).filter { !isLiteral(it) } to true
            }
            if (t.isWord(setOf("IN", "LIKE", "ILIKE", "BETWEEN"))) {
                val end = if (k > from && tokens[k - 1].isWord("NOT")) k - 1 else k
                if (end == from) return emptyList<Span>() to false
                val left = Span(from, end)
                val literalsAfter = (k + 1 until to).all { i ->
                    val x = tokens[i]
                    x.type == SqlTokenType.NUMBER || x.type == SqlTokenType.STRING || x.isSymbol("(") || x.isSymbol(")") ||
                        x.isSymbol(",") || x.isSymbol("-") || x.isWord("AND") || x.isWord("TRUE") || x.isWord("FALSE")
                }
                return (if (isLiteral(left)) emptyList() else listOf(left)) to literalsAfter
            }
        }
        return emptyList<Span>() to false
    }

    /** Whether the condition from [from] until [to] has numbers and numeric columns only (no texts, functions, other columns). */
    private fun hasNumbersOnly(from: Int, to: Int, ctx: Ctx): Boolean {
        var k = from
        while (k < to) {
            val t = tokens[k]
            when (t.type) {
                SqlTokenType.STRING -> return false
                SqlTokenType.SYMBOL -> if (t.text == "||") return false
                SqlTokenType.WORD, SqlTokenType.QUOTED -> if (!t.isWord(setOf("AND", "BETWEEN", "NOT", "IN"))) {
                    val end = if (k + 2 < to && tokens[k + 1].isSymbol(".")) k + 3 else k + 1
                    if (!isNumericColumn(Span(k, end), ctx)) return false
                    k = end - 1
                }
                else -> {}
            }
            k++
        }
        return true
    }

    /** Whether [span] is a column whose numbers MOLAP compares as such, a null among them failing (not one of any Number). */
    private fun isNumericColumn(span: Span, ctx: Ctx): Boolean {
        val n = span.end - span.start
        val t = tokens[span.start]
        val named = t.type == SqlTokenType.WORD || t.type == SqlTokenType.QUOTED
        val (qualifier, name) = when {
            n == 1 && named && t.value.uppercase() !in KEYWORDS -> null to t.value
            n == 3 && named && tokens[span.start + 1].isSymbol(".") -> t.value to tokens[span.start + 2].value
            else -> return false
        }
        val actual = try { resolve(ctx.rel, qualifier, name, t.position) } catch (e: SqlException) { null } ?: return false
        return ctx.rel.frame.getColumnClass(actual).let { it in NUMBERS && it != Number::class }
    }

    private fun isLiteral(span: Span): Boolean {
        if (span.end - span.start == 2 && tokens[span.start].isWord(setOf("DATE", "TIMESTAMP")) && tokens[span.start + 1].type == SqlTokenType.STRING) return true
        var k = span.start
        if (k < span.end && tokens[k].isSymbol("-")) k++
        if (k != span.end - 1) return false
        val t = tokens[k]
        return t.type == SqlTokenType.NUMBER || t.type == SqlTokenType.STRING || t.isWord("TRUE") || t.isWord("FALSE")
    }

    /**
     * `CASE [operand] WHEN … THEN … [ELSE …] END` at [i]: its conditions as SQL takes them, a null one false (MOLAP's
     * IF is null where its condition is).
     */
    private fun case(i: Int, to: Int, ctx: Ctx, e: Emitter, whole: Span): Int {
        var depth = 0
        var cases = 0
        var end = -1
        val markers = ArrayList<Int>()
        for (k in i until to) {
            val t = tokens[k]
            if (t.isSymbol("(")) depth++
            if (t.isSymbol(")")) depth--
            if (depth != 0 || isColumnOfTable(k)) continue
            if (t.isWord("CASE")) cases++
            if (t.isWord("END")) {
                cases--
                if (cases == 0) {
                    end = k
                    break
                }
            }
            if (cases == 1 && t.isWord(setOf("WHEN", "THEN", "ELSE"))) markers.add(k)
        }
        val caseToken = tokens[i]
        if (end < 0) error("CASE without END", caseToken)
        val firstWhen = markers.firstOrNull() ?: error("CASE needs a WHEN", caseToken)
        if (!tokens[firstWhen].isWord("WHEN")) error("Expected WHEN", tokens[firstWhen])
        val operand = Span(i + 1, firstWhen)
        e.emit("CASE", caseToken.position)
        var m = 0
        while (m < markers.size && tokens[markers[m]].isWord("WHEN")) {
            val w = markers[m]
            val then = markers.getOrNull(m + 1)?.takeIf { tokens[it].isWord("THEN") } ?: error("Expected THEN after WHEN", tokens[w])
            val next = markers.getOrNull(m + 2) ?: end
            e.emit("WHEN", tokens[w].position)
            if (then == w + 1) error("Missing condition after WHEN", tokens[w])
            if (operand.start == operand.end) {
                truth(w + 1, then, ctx, e, whole, negate = false, definite = true)
            } else {
                val value = Span(w + 1, then)
                if (isIntricate(operand) || isIntricate(value)) {
                    e.emit("$IS_TRUE( ${LOGIC}COMPARE(", tokens[w].position)
                    operand(operand, ctx, e, whole)
                    e.emit(",", tokens[w].position)
                    operand(value, ctx, e, whole)
                    e.emit(", '=' ) )", tokens[w].position)
                } else compared(operand, "=", value, false, ctx, e, whole)
            }
            e.emit("THEN", tokens[then].position)
            if (next == then + 1) error("Missing value after THEN", tokens[then])
            branch(Span(then + 1, next), ctx, e, whole)
            m += 2
        }
        if (m < markers.size) {
            val elseIndex = markers[m]
            if (!tokens[elseIndex].isWord("ELSE") || m != markers.size - 1) error("Unexpected ${tokens[elseIndex].describe()} in CASE", tokens[elseIndex])
            if (elseIndex + 1 == end) error("Missing value after ELSE", tokens[elseIndex])
            e.emit("ELSE", tokens[elseIndex].position)
            branch(Span(elseIndex + 1, end), ctx, e, whole)
        }
        e.emit("END", tokens[end].position)
        return end + 1
    }

    /** The end of the operand of a NOT starting at [from]: the next AND, OR, XOR, THEN, ELSE, WHEN or END at its level. */
    private fun operandOfNot(from: Int, to: Int): Int {
        var depth = 0
        var between = false
        var cases = 0
        for (k in from until to) {
            val t = tokens[k]
            if (t.isSymbol("(")) depth++
            if (t.isSymbol(")")) {
                if (depth == 0) return k
                depth--
            }
            if (depth != 0 || isColumnOfTable(k)) continue
            if (t.isSymbol(",")) return k
            when {
                t.isWord("CASE") -> cases++
                t.isWord("END") && cases > 0 -> cases--
                cases > 0 -> {}
                t.isWord("BETWEEN") -> between = true
                t.isWord("AND") && between -> between = false
                t.isWord(setOf("AND", "OR", "XOR", "THEN", "ELSE", "WHEN", "END")) -> return k
            }
        }
        return to
    }

    private fun depthAt(from: Int, to: Int): Int {
        var depth = 0
        for (k in from until to) {
            if (tokens[k].isSymbol("(")) depth++
            if (tokens[k].isSymbol(")")) depth--
        }
        return depth
    }

    /** An aggregate function at [i]: registered in the context's aggregations, emitted as the column of its values. */
    private fun aggregate(i: Int, to: Int, ctx: Ctx, e: Emitter): Int {
        val t = tokens[i]
        val agg = ctx.agg ?: error("Aggregate functions are not allowed in ${ctx.clause}", t)
        val name = t.value.uppercase()
        val close = closing(i + 1, to)
        var end = close + 1
        var argumentsStart = i + 2
        val distinct = tokens[argumentsStart].isWord("DISTINCT")
        if (distinct || tokens[argumentsStart].isWord("ALL")) argumentsStart++
        val arguments = if (argumentsStart == close) emptyList() else split(argumentsStart, close, ",", false)
        for (a in arguments) if (a.start == a.end) error("Missing argument of $name", tokens[a.start])
        var parameter = 0.0
        var argument: Span? = null
        fun arity(n: Int) {
            if (arguments.size != n) error("$name takes $n argument${if (n > 1) "s" else ""}", t)
        }
        val kind = when (name) {
            "COUNT" -> when {
                arguments.size == 1 && arguments[0].end - arguments[0].start == 1 && tokens[arguments[0].start].isSymbol("*") -> {
                    if (distinct) error("COUNT(DISTINCT *) is not supported", t)
                    AggKind.COUNT_STAR
                }
                else -> { arity(1); argument = arguments[0]; if (distinct) AggKind.COUNT_DISTINCT else AggKind.COUNT }
            }
            "PERCENTILE_CONT" -> {
                arity(1)
                parameter = number(arguments[0], name)
                if (!(tokens.getOrNull(end)?.isWord("WITHIN") == true && tokens.getOrNull(end + 1)?.isWord("GROUP") == true &&
                        tokens.getOrNull(end + 2)?.isSymbol("(") == true)) error("Expected WITHIN GROUP (ORDER BY …) after PERCENTILE_CONT(…)", tokens[end])
                val groupClose = closing(end + 2, to)
                if (!tokens[end + 3].isWord("ORDER") || !tokens[end + 4].isWord("BY")) error("Expected ORDER BY in WITHIN GROUP", tokens[end + 3])
                var orderEnd = groupClose
                if (tokens[orderEnd - 1].isWord("DESC")) {
                    parameter = 1 - parameter
                    orderEnd--
                } else if (tokens[orderEnd - 1].isWord("ASC")) orderEnd--
                argument = Span(end + 5, orderEnd)
                end = groupClose + 1
                AggKind.QUANTILE
            }
            "QUANTILE", "QUANTILE_CONT" -> {
                arity(2)
                argument = arguments[0]
                parameter = number(arguments[1], name)
                AggKind.QUANTILE
            }
            else -> {
                arity(1)
                argument = arguments[0]
                AGGREGATE_KINDS[name] ?: error("Unknown aggregate function $name", t)
            }
        }
        if (distinct && kind != AggKind.COUNT_DISTINCT) error("DISTINCT is only supported in COUNT(DISTINCT …)", t)
        if (kind == AggKind.QUANTILE && parameter !in 0.0..1.0) error("The fraction of $name is from 0 to 1: $parameter", t)
        if (tokens.getOrNull(end)?.isWord("FILTER") == true) error("FILTER is not supported", tokens[end])
        if (tokens.getOrNull(end)?.isWord("OVER") == true) error("Window functions (OVER) are not supported", tokens[end])
        // the argument as a column of the rows aggregated
        val column = argument?.let { span ->
            if (hasAggregate(span)) error("Aggregate functions cannot be nested", tokens[span.start])
            val translated = translate(span, Ctx(ctx.rel, "the argument of $name", aliases = emptyMap())).let {
                // a NULL has no class: a number here
                if (kind in NUMERIC_AGGREGATES && it.text == "NULL") Translated("$TO_NUMBER(NULL)", null, 0) else it
            }
            val c = translated.bare ?: agg.argumentColumns.getOrPut(translated.text) {
                fresh("x").also { agg.source = agg.source.addExpression(it, translated.text) }
            }
            if (kind in NUMERIC_AGGREGATES) {
                val type = agg.source.getColumnClass(c)
                if (type !in NUMBERS) error("$name needs numbers, not ${type.simpleName} values" + (if (RangeOrder.isOpen(type)) ": CAST(x AS DOUBLE) takes those among others" else ""), tokens[span.start])
            }
            c
        }
        val signature = "$kind|$column|$parameter"
        val into = agg.bySignature.getOrPut(signature) {
            fresh("a").also { agg.specs.add(AggSpec(kind, column, parameter, it)) }
        }
        e.emit(bracket(into, t.position), t.position, into)
        return end
    }

    private fun number(span: Span, function: String): Double {
        var sign = 1.0
        var k = span.start
        if (tokens[k].isSymbol("-")) { sign = -1.0; k++ }
        val t = tokens[k]
        if (k != span.end - 1 || t.type != SqlTokenType.NUMBER) error("$function takes a number here", tokens[span.start])
        return sign * t.text.toDouble()
    }

    /** The [frame] with the [column] computed by the [expression] (already checked). */
    protected abstract fun AnyFrame.addExpression(column: String, expression: String): AnyFrame

    private fun stringLiteral(value: String): String =
        "'" + value.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "\\r") + "'"

    private fun numberLiteral(t: SqlToken): String {
        val text = t.text
        if (text.all { it.isDigit() }) {
            val v = text.toLongOrNull() ?: return "$text.0"
            return if (v > Int.MAX_VALUE) "${text}L" else text
        }
        return text
    }

    companion object {
        /** The words of the expressions that are not names of columns. */
        val KEYWORDS = setOf("AND", "OR", "NOT", "XOR", "IS", "IN", "BETWEEN", "LIKE", "ILIKE", "CASE", "WHEN", "THEN", "ELSE", "END", "NULL", "TRUE", "FALSE", "IF")

        val AGGREGATE_KINDS = mapOf(
            "SUM" to AggKind.SUM, "AVG" to AggKind.AVG, "MEAN" to AggKind.AVG, "MIN" to AggKind.MIN, "MAX" to AggKind.MAX,
            "MEDIAN" to AggKind.MEDIAN, "STDDEV" to AggKind.STDDEV_SAMP, "STDDEV_SAMP" to AggKind.STDDEV_SAMP, "STD" to AggKind.STDDEV_SAMP,
            "STDDEV_POP" to AggKind.STDDEV_POP, "VARIANCE" to AggKind.VAR_SAMP, "VAR_SAMP" to AggKind.VAR_SAMP, "VAR" to AggKind.VAR_SAMP,
            "VAR_POP" to AggKind.VAR_POP, "FIRST" to AggKind.FIRST, "ANY_VALUE" to AggKind.FIRST, "ARBITRARY" to AggKind.FIRST,
            "LAST" to AggKind.LAST,
        )

        val AGGREGATES = AGGREGATE_KINDS.keys + setOf("COUNT", "PERCENTILE_CONT", "QUANTILE", "QUANTILE_CONT")

        /** Aggregate functions that are functions of MOLAP's language too when given several arguments. */
        val ROW_FUNCTIONS_TOO = setOf("SUM", "MIN", "MAX")

        val NUMERIC_AGGREGATES = setOf(AggKind.SUM, AggKind.AVG, AggKind.MEDIAN, AggKind.QUANTILE, AggKind.STDDEV_SAMP, AggKind.STDDEV_POP, AggKind.VAR_SAMP, AggKind.VAR_POP)

        val NUMBERS = setOf(Double::class, Float::class, Int::class, Long::class, Short::class, Byte::class, Number::class)

        /** The functions of SQL under another name in MOLAP's language. */
        val FUNCTION_ALIASES = mapOf(
            "LEN" to "LENGTH", "CHAR_LENGTH" to "LENGTH", "CHARACTER_LENGTH" to "LENGTH", "STRLEN" to "LENGTH",
            "SUBSTR" to "SUBSTRING", "IFNULL" to "COALESCE", "NVL" to "COALESCE",
            "DATEDIFF" to "DATE_DIFF", "REGEXP_LIKE" to "REGEXP_MATCHES", "POWER" to "POW", "CEILING" to "CEIL",
            "LCASE" to "LOWER", "UCASE" to "UPPER",
        )

        /** The words of the conditions on values. */
        private val OPERATORS = setOf("IN", "BETWEEN", "LIKE", "ILIKE", "IS")

        /** The words that an operand of a condition is between. */
        private val AROUND_OPERANDS = OPERATORS + setOf("AND", "OR", "XOR", "NOT", "WHEN", "THEN", "ELSE", "IF", "AS", "DISTINCT", "ALL")

        /** The words that make a date or a time. */
        private val TIME_WORDS = setOf("DATE", "TIMESTAMP", "DATETIME", "TO_DATE", "TO_DATETIME")

        private val COMPARISONS = setOf("=", "==", "!=", "<>", "<", ">", "<=", ">=")

        private val SYMBOL_NORMS = mapOf("<>" to "!=", "==" to "=")

        /** A frame of one row and no column of its own (a SELECT without FROM). */
        fun oneRow(): Relation = Relation(
            ColumnStoreDataFrame(org.molap.index.IntegerRangeUniqueIndex(0, 0), listOf("__sql_one" to org.molap.dataframe.IntColumn(intArrayOf(1)))).anyFrame(),
            emptyList(),
        )
    }
}
