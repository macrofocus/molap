/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

// The statements of a query, their expressions kept as spans of tokens (translated to MOLAP's expression language when
// run, where the columns they name are known).

/**
 * The tokens from [start] (included) to [end] (excluded) of the query: an expression.
 *
 * @author Luc Girardin
 */
internal class Span(val start: Int, val end: Int)

/**
 * A parsed query: a SELECT, several combined, or one with common table expressions.
 *
 * @author Luc Girardin
 */
internal sealed class Query

/**
 * `WITH [RECURSIVE] name [(columns)] AS (query), … body`: if it [isRecursive], a query may read its own rows.
 *
 * @author Luc Girardin
 */
internal class With(val ctes: List<Cte>, val body: Query, val isRecursive: Boolean) : Query()

/**
 * A common table expression: its [name], the names of its columns if they are given, and its [query].
 *
 * @author Luc Girardin
 */
internal class Cte(val name: String, val columns: List<String>?, val query: Query, val position: Int)

/**
 * How two queries are combined.
 *
 * @author Luc Girardin
 */
internal enum class SetOperation { UNION_ALL, UNION, EXCEPT, INTERSECT }

/**
 * Queries combined by set operations, left to right, then ordered and limited.
 *
 * @author Luc Girardin
 */
internal class Compound(
    val terms: List<Query>,
    val operations: List<SetOperation>,
    val orderBy: List<OrderItem>,
    val limit: Long?,
    val offset: Long?,
) : Query()

/**
 * A `SELECT … FROM … WHERE … GROUP BY … HAVING …`, with its order and limit.
 *
 * @author Luc Girardin
 */
internal class Select(
    val distinct: Boolean,
    val items: List<SelectItem>,
    val from: FromItem?,
    val where: Span?,
    val groupBy: List<Span>,
    val having: Span?,
    val position: Int,
) : Query() {
    var orderBy: List<OrderItem> = emptyList()
    var limit: Long? = null
    var offset: Long? = null
}

/**
 * An item of the list of a SELECT.
 *
 * @author Luc Girardin
 */
internal sealed class SelectItem {
    /** `*` or `t.*`. */
    class Star(val qualifier: String?, val position: Int) : SelectItem()

    /** An expression, with its [alias] if it has one. */
    class Expr(val span: Span, val alias: String?) : SelectItem()
}

/**
 * An expression of an ORDER BY, with its order and the place of the nulls.
 *
 * @author Luc Girardin
 */
internal class OrderItem(val span: Span, val descending: Boolean, val nullsFirst: Boolean)

/**
 * What a FROM reads its rows from.
 *
 * @author Luc Girardin
 */
internal sealed class FromItem {
    /** A table by its [name]. */
    class Table(val name: String, val alias: String?, val position: Int) : FromItem()

    /** The result of a query in parentheses. */
    class Subquery(val query: Query, val alias: String?, val position: Int) : FromItem()

    /** What a table function gives for its [arguments]. */
    class Function(val name: String, val arguments: List<Argument>, val alias: String?, val position: Int) : FromItem()

    /** The rows of [left] joined with those of [right], [on] a condition or [using] the columns with the same names. */
    class Join(val left: FromItem, val right: FromItem, val type: JoinKind, val on: Span?, val using: List<Pair<String, Int>>?, val position: Int) : FromItem()
}

/**
 * An argument of a table function: `'from'`, or with the [name] of its parameter `weight => 'km'`. It is a [query] in parentheses, or a
 * [token]: a name, a text, a number, which may be [negative].
 *
 * @author Luc Girardin
 */
internal class Argument(val name: String?, val query: Query?, val token: SqlToken, val negative: Boolean, val position: Int)

/**
 * The type of a join.
 *
 * @author Luc Girardin
 */
internal enum class JoinKind { INNER, LEFT, RIGHT, FULL, CROSS }

/**
 * Recursive-descent parser of the SELECT statements of [SqlContext].
 *
 * @author Luc Girardin
 */
internal class SqlParser(private val query: String, private val tokens: List<SqlToken>) {
    private var index = 0

    private val current: SqlToken get() = tokens[index]

    private fun peek(offset: Int): SqlToken = tokens[minOf(index + offset, tokens.size - 1)]

    private fun next(): SqlToken = tokens[index].also { if (it.type != SqlTokenType.EOF) index++ }

    private fun error(message: String, token: SqlToken = current): Nothing = throw SqlException(message, query, token.position)

    private fun atWord(word: String) = current.isWord(word)

    private fun acceptWord(word: String): Boolean = atWord(word).also { if (it) next() }

    private fun expectWord(word: String): SqlToken {
        if (!atWord(word)) error("Expected $word but found ${current.describe()}")
        return next()
    }

    private fun atSymbol(symbol: String) = current.isSymbol(symbol)

    private fun acceptSymbol(symbol: String): Boolean = atSymbol(symbol).also { if (it) next() }

    private fun expectSymbol(symbol: String): SqlToken {
        if (!atSymbol(symbol)) error("Expected '$symbol' but found ${current.describe()}")
        return next()
    }

    fun parseStatement(): Query {
        if (current.type == SqlTokenType.EOF) error("Empty query")
        // the parser and the translation call themselves for each: an error rather than an overflow of the stack
        var depth = 0
        for (t in tokens) {
            if (t.isSymbol("(") && ++depth > MAXIMUM_DEPTH) error("Nested more than $MAXIMUM_DEPTH levels deep", t)
            if (t.isSymbol(")")) depth--
        }
        val q = query()
        while (acceptSymbol(";")) continue
        if (current.type != SqlTokenType.EOF) {
            if (current.isWord(UNSUPPORTED_CLAUSES)) error("${current.value.uppercase()} is not supported")
            error("Unexpected ${current.describe()}")
        }
        return q
    }

    private fun query(): Query {
        if (atWord("WITH")) {
            next()
            // unless it is a name
            val isRecursive = atWord("RECURSIVE") && !peek(1).isWord("AS") && !peek(1).isSymbol("(")
            if (isRecursive) next()
            val ctes = ArrayList<Cte>()
            do {
                val nameToken = current
                val name = name("the name of a WITH query")
                val columns = if (atSymbol("(")) names() else null
                expectWord("AS")
                expectSymbol("(")
                val q = query()
                expectSymbol(")")
                ctes.add(Cte(name, columns, q, nameToken.position))
            } while (acceptSymbol(","))
            return With(ctes, query(), isRecursive)
        }
        return compound()
    }

    private fun compound(): Query {
        if (!atWord("SELECT") && !atSymbol("(")) {
            if (current.isWord(UNSUPPORTED_STATEMENTS)) error("Only SELECT queries are supported, not ${current.value.uppercase()}")
            error("Expected SELECT but found ${current.describe()}")
        }
        val terms = arrayListOf(term())
        val operations = ArrayList<SetOperation>()
        while (true) {
            val t = current
            val operation = when {
                t.isWord("UNION") -> {
                    next()
                    if (acceptWord("ALL")) SetOperation.UNION_ALL else { acceptWord("DISTINCT"); SetOperation.UNION }
                }
                t.isWord("EXCEPT") || t.isWord("MINUS") -> {
                    next()
                    if (atWord("ALL")) error("EXCEPT ALL is not supported")
                    acceptWord("DISTINCT")
                    SetOperation.EXCEPT
                }
                t.isWord("INTERSECT") -> {
                    next()
                    if (atWord("ALL")) error("INTERSECT ALL is not supported")
                    acceptWord("DISTINCT")
                    SetOperation.INTERSECT
                }
                else -> null
            } ?: break
            operations.add(operation)
            terms.add(term())
        }
        val orderBy = orderBy()
        val (limit, offset) = limitOffset()
        val single = terms.singleOrNull()
        if (single is Select && (orderBy.isEmpty() || single.orderBy.isEmpty()) && ((limit == null && offset == null) || (single.limit == null && single.offset == null))) {
            if (orderBy.isNotEmpty()) single.orderBy = orderBy
            if (limit != null || offset != null) {
                single.limit = limit
                single.offset = offset
            }
            return single
        }
        return Compound(terms, operations, orderBy, limit, offset)
    }

    private fun term(): Query {
        if (acceptSymbol("(")) {
            val q = query()
            expectSymbol(")")
            return q
        }
        return selectCore()
    }

    private fun selectCore(): Select {
        val selectToken = expectWord("SELECT")
        val distinct = when {
            acceptWord("DISTINCT") -> {
                if (atWord("ON")) error("DISTINCT ON is not supported")
                true
            }
            else -> { acceptWord("ALL"); false }
        }
        val items = ArrayList<SelectItem>()
        do items.add(selectItem()) while (acceptSymbol(","))
        val from = if (acceptWord("FROM")) from() else null
        val where = if (acceptWord("WHERE")) expression("WHERE") else null
        val groupBy = ArrayList<Span>()
        if (atWord("GROUP")) {
            next()
            expectWord("BY")
            if (current.isWord(setOf("ROLLUP", "CUBE", "GROUPING")) && peek(1).isSymbol("(") || current.isWord("ALL")) {
                error("GROUP BY ${current.value.uppercase()} is not supported")
            }
            do groupBy.add(expression("GROUP BY")) while (acceptSymbol(","))
        }
        val having = if (acceptWord("HAVING")) expression("HAVING") else null
        if (current.isWord(setOf("WINDOW", "QUALIFY"))) error("${current.value.uppercase()} is not supported")
        return Select(distinct, items, from, where, groupBy, having, selectToken.position)
    }

    private fun selectItem(): SelectItem {
        if (atSymbol("*")) return SelectItem.Star(null, next().position)
        if ((current.type == SqlTokenType.WORD || current.type == SqlTokenType.QUOTED) && peek(1).isSymbol(".") && peek(2).isSymbol("*")) {
            val q = next()
            next()
            next()
            return SelectItem.Star(q.value, q.position)
        }
        val span = expression("SELECT")
        val alias = alias(RESERVED_AFTER_ITEM)
        return SelectItem.Expr(span, alias)
    }

    /** An alias: `AS name`, or a name not among the [reserved] words. */
    private fun alias(reserved: Set<String>): String? {
        if (acceptWord("AS")) return name("an alias")
        val t = current
        if (t.type == SqlTokenType.QUOTED || (t.type == SqlTokenType.WORD && !t.isWord(reserved))) return next().value
        return null
    }

    private fun name(what: String): String {
        val t = current
        if (t.type != SqlTokenType.WORD && t.type != SqlTokenType.QUOTED) error("Expected $what but found ${t.describe()}")
        return next().value
    }

    private fun names(): List<String> {
        expectSymbol("(")
        val names = ArrayList<String>()
        do names.add(name("a column name")) while (acceptSymbol(","))
        expectSymbol(")")
        return names
    }

    private fun namesWithPositions(): List<Pair<String, Int>> {
        expectSymbol("(")
        val names = ArrayList<Pair<String, Int>>()
        do {
            val p = current.position
            names.add(name("a column name") to p)
        } while (acceptSymbol(","))
        expectSymbol(")")
        return names
    }

    private fun from(): FromItem {
        var left = tableFactor()
        while (true) {
            val t = current
            if (acceptSymbol(",")) {
                left = FromItem.Join(left, tableFactor(), JoinKind.CROSS, null, null, t.position)
                continue
            }
            if (t.isWord("NATURAL")) error("NATURAL JOIN is not supported")
            val kind = when {
                t.isWord("JOIN") -> JoinKind.INNER
                t.isWord("INNER") -> { next(); JoinKind.INNER }
                t.isWord("LEFT") -> { next(); acceptWord("OUTER"); JoinKind.LEFT }
                t.isWord("RIGHT") -> { next(); acceptWord("OUTER"); JoinKind.RIGHT }
                t.isWord("FULL") -> { next(); acceptWord("OUTER"); JoinKind.FULL }
                t.isWord("CROSS") -> { next(); JoinKind.CROSS }
                t.isWord("SEMI") || t.isWord("ANTI") || t.isWord("ASOF") || t.isWord("LATERAL") || t.isWord("POSITIONAL") ->
                    error("${t.value.uppercase()} JOIN is not supported")
                else -> null
            } ?: return left
            expectWord("JOIN")
            val right = tableFactor()
            var on: Span? = null
            var using: List<Pair<String, Int>>? = null
            if (kind != JoinKind.CROSS) {
                when {
                    acceptWord("ON") -> on = expression("ON")
                    acceptWord("USING") -> using = namesWithPositions()
                    else -> error("Expected ON or USING after the JOIN but found ${current.describe()}")
                }
            }
            left = FromItem.Join(left, right, kind, on, using, t.position)
        }
    }

    private fun tableFactor(): FromItem {
        val t = current
        if (acceptSymbol("(")) {
            if (atWord("SELECT") || atWord("WITH") || atSymbol("(")) {
                val q = query()
                expectSymbol(")")
                return FromItem.Subquery(q, alias(RESERVED_AFTER_TABLE), t.position)
            }
            val inner = from()
            expectSymbol(")")
            return inner
        }
        if (t.type != SqlTokenType.WORD && t.type != SqlTokenType.QUOTED) error("Expected a table but found ${t.describe()}")
        next()
        if (atSymbol("(")) {
            val arguments = arguments()
            return FromItem.Function(t.value, arguments, alias(RESERVED_AFTER_TABLE), t.position)
        }
        if (atSymbol(".")) error("Qualified table names are not supported: register the table under a name of its own", t)
        return FromItem.Table(t.value, alias(RESERVED_AFTER_TABLE), t.position)
    }

    /** The arguments of a table function, in parentheses. */
    private fun arguments(): List<Argument> {
        expectSymbol("(")
        val arguments = ArrayList<Argument>()
        if (!atSymbol(")")) do {
            val name = if (current.type == SqlTokenType.WORD && peek(1).isSymbol("=>")) next().value.also { next() } else null
            val t = current
            if (acceptSymbol("(")) {
                if (!atWord("SELECT") && !atWord("WITH") && !atSymbol("(")) error("Expected a query in the parentheses but found ${current.describe()}")
                arguments.add(Argument(name, query(), t, false, t.position))
                expectSymbol(")")
                continue
            }
            val negative = acceptSymbol("-")
            val value = current
            if (value.type == SqlTokenType.EOF || value.type == SqlTokenType.SYMBOL || (negative && value.type != SqlTokenType.NUMBER)) error("Expected an argument but found ${value.describe()}")
            next()
            if (!atSymbol(",") && !atSymbol(")")) error("Expected ',' or ')' but found ${current.describe()}: an argument of a table function is a table, a column, a text, a number or a query in parentheses")
            arguments.add(Argument(name, null, value, negative, t.position))
        } while (acceptSymbol(","))
        expectSymbol(")")
        return arguments
    }

    private fun orderBy(): List<OrderItem> {
        if (!atWord("ORDER")) return emptyList()
        next()
        expectWord("BY")
        val items = ArrayList<OrderItem>()
        do {
            val span = expression("ORDER BY")
            val descending = when {
                acceptWord("DESC") -> true
                else -> { acceptWord("ASC"); false }
            }
            var nullsFirst = false
            if (acceptWord("NULLS")) {
                nullsFirst = when {
                    acceptWord("FIRST") -> true
                    acceptWord("LAST") -> false
                    else -> error("Expected FIRST or LAST after NULLS")
                }
            }
            items.add(OrderItem(span, descending, nullsFirst))
        } while (acceptSymbol(","))
        return items
    }

    private fun limitOffset(): Pair<Long?, Long?> {
        var limit: Long? = null
        var offset: Long? = null
        repeat(2) {
            if (limit == null && acceptWord("LIMIT")) {
                limit = if (acceptWord("ALL")) Long.MAX_VALUE else count("LIMIT")
            } else if (offset == null && acceptWord("OFFSET")) {
                offset = count("OFFSET")
                if (!acceptWord("ROWS")) acceptWord("ROW")
            }
        }
        if (atWord("FETCH")) error("FETCH is not supported: use LIMIT")
        return limit to offset
    }

    private fun count(what: String): Long {
        val t = current
        if (t.type != SqlTokenType.NUMBER) error("Expected a number of rows after $what but found ${t.describe()}")
        next()
        return t.text.toLongOrNull()?.takeIf { it >= 0 } ?: error("Not a number of rows: ${t.text}", t)
    }

    /**
     * The span of the expression at the current token, up to (excluding) a comma, a closing parenthesis or a word of
     * the statement at its level, or an alias following an operand. [clause] names the clause for errors.
     */
    private fun expression(clause: String): Span {
        val start = index
        var depth = 0
        var previous: SqlToken? = null
        while (true) {
            val t = current
            if (t.type == SqlTokenType.EOF) break
            if (depth == 0) {
                if (t.isSymbol(",") || t.isSymbol(")") || t.isSymbol(";")) break
                if (t.type == SqlTokenType.WORD) {
                    val upper = t.value.uppercase()
                    val function = peek(1).isSymbol("(")
                    val withinGroup = upper == "GROUP" && previous?.isWord("WITHIN") == true
                    if (upper in STOP_WORDS && !(function && upper in FUNCTION_WORDS) && !withinGroup) break
                    // an alias without AS after an operand
                    if (previous != null && endsOperand(previous) && upper !in EXPRESSION_WORDS && !function) break
                }
                if (t.type == SqlTokenType.QUOTED && previous != null && endsOperand(previous)) break
            }
            if (t.isSymbol("(")) depth++
            if (t.isSymbol(")")) depth--
            previous = next()
        }
        if (index == start) error("Expected an expression in $clause but found ${current.describe()}")
        return Span(start, index)
    }

    private fun endsOperand(t: SqlToken): Boolean = when (t.type) {
        SqlTokenType.QUOTED, SqlTokenType.STRING, SqlTokenType.NUMBER -> true
        SqlTokenType.SYMBOL -> t.text == ")"
        SqlTokenType.WORD -> t.value.uppercase().let { it !in EXPRESSION_WORDS || it in OPERAND_WORDS }
        SqlTokenType.EOF -> false
    }

    companion object {
        /** The levels of parentheses, as in an expression. */
        const val MAXIMUM_DEPTH = 200

        /** Words that end an expression at its level (the clauses of a statement). */
        val STOP_WORDS = setOf(
            "FROM", "WHERE", "GROUP", "HAVING", "ORDER", "LIMIT", "OFFSET", "UNION", "EXCEPT", "MINUS", "INTERSECT", "AS",
            "ON", "USING", "JOIN", "INNER", "LEFT", "RIGHT", "FULL", "CROSS", "NATURAL", "OUTER", "ASC", "DESC", "NULLS",
            "WINDOW", "QUALIFY", "FETCH", "SELECT",
        )

        /** Stop words that are functions when followed by a parenthesis. */
        val FUNCTION_WORDS = setOf("LEFT", "RIGHT")

        /** Words of expressions: never an alias without AS. */
        val EXPRESSION_WORDS = setOf(
            "AND", "OR", "NOT", "XOR", "IS", "IN", "BETWEEN", "LIKE", "ILIKE", "CASE", "WHEN", "THEN", "ELSE", "END",
            "NULL", "TRUE", "FALSE", "IF", "DISTINCT", "WITHIN", "OVER", "FILTER", "ESCAPE", "SIMILAR", "GLOB",
        )

        /** Expression words that end an operand. */
        val OPERAND_WORDS = setOf("NULL", "TRUE", "FALSE", "END")

        val RESERVED_AFTER_ITEM = STOP_WORDS + EXPRESSION_WORDS

        val RESERVED_AFTER_TABLE = STOP_WORDS + setOf("SEMI", "ANTI", "ASOF", "LATERAL", "POSITIONAL")

        val UNSUPPORTED_STATEMENTS = setOf("INSERT", "UPDATE", "DELETE", "CREATE", "DROP", "ALTER", "COPY", "EXPLAIN", "PIVOT", "UNPIVOT", "DESCRIBE", "SHOW")

        val UNSUPPORTED_CLAUSES = setOf("WINDOW", "QUALIFY", "FETCH", "FOR")
    }
}
