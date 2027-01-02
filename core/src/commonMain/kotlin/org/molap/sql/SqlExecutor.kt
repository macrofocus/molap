/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

import org.molap.dataframe.AbstractDataFrame
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.ComputedFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.JoinType
import org.molap.dataframe.ObjectColumn
import org.molap.dataframe.StillFrame
import org.molap.dataframe.TemporalColumns
import org.molap.dataframe.add
import org.molap.dataframe.canChange
import org.molap.dataframe.columnSlice
import org.molap.dataframe.concat
import org.molap.dataframe.distinct
import org.molap.dataframe.drop
import org.molap.dataframe.filter
import org.molap.dataframe.filterRows
import org.molap.dataframe.join
import org.molap.dataframe.matchingRows
import org.molap.dataframe.readValues
import org.molap.dataframe.rename
import org.molap.dataframe.select
import org.molap.dataframe.sortedAddresses
import org.molap.dataframe.take
import org.molap.dataframe.toColumnStore
import org.molap.dataframe.withAtMost
import org.molap.dataframe.withComputedColumn
import org.molap.dataframe.withTypes
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.exactly
import org.molap.expression.ColumnExpression
import org.molap.expression.Expression
import org.molap.expression.ExpressionParser
import org.molap.expression.FunctionExpression
import org.molap.expression.IfExpression
import org.molap.expression.ObjectLiteral
import org.molap.expression.TIME_CLASSES
import org.molap.expression.TypedNull
import org.molap.expression.asTime
import org.molap.expression.commonTime
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.subset.RangeOrder
import kotlin.reflect.KClass

/**
 * Runs a parsed query by translating it to the operations of MOLAP: FROM and JOIN to the frames registered and their
 * joins on equal keys, WHERE and HAVING to filters and the items of the SELECT to columns computed (both on whole
 * columns, [org.molap.expression.VectorizedExpression]), GROUP BY to the grouping kernel of MOLAP and its aggregations
 * ([aggregateFrame]), ORDER BY to a sort, DISTINCT, LIMIT and OFFSET, UNION, EXCEPT and INTERSECT to theirs. The
 * result is a view of the frames queried where those operations give one.
 *
 * @author Luc Girardin
 */
internal class SqlExecutor(query: String, tokens: List<SqlToken>, private val tables: (String) -> DataFrame<*, String, *>?) :
    SqlTranslator(query, tokens) {

    fun run(q: Query): AnyFrame = execute(q, emptyMap())

    override fun AnyFrame.addExpression(column: String, expression: String): AnyFrame = add(column, expression).anyFrame()

    private fun execute(q: Query, ctes: Map<String, AnyFrame>): AnyFrame = when (q) {
        is With -> execute(q.body, within(q, ctes))
        is Compound -> compound(q, ctes)
        is Select -> select(q, ctes)
    }

    /**
     * The columns of the frames of this query that are NULL whatever the rows, told by the query: they have no class, and take that of the
     * others in a UNION. Those of a frame without any are not there.
     */
    private val nulls = ArrayList<Pair<AnyFrame, Set<String>>>()

    /** The columns of the [frame] that are NULL whatever the rows. */
    fun nullsOf(frame: AnyFrame): Set<String> =
        nulls.lastOrNull { it.first === frame }?.second ?: (frame as? AbstractDataFrame<*, *, *>)?.nullColumns?.mapTo(HashSet()) { it.toString() } ?: emptySet()

    /** This frame, its columns [names] known to be NULL whatever the rows. */
    private fun AnyFrame.withNulls(names: Set<String>): AnyFrame = also { if (names.isNotEmpty()) nulls.add(it to names) }

    /** The [ctes] and the queries of the WITH of [q], by their names in lower case. */
    private fun within(q: With, ctes: Map<String, AnyFrame>): Map<String, AnyFrame> {
        var scope = ctes
        for (cte in q.ctes) {
            var frame = if (q.isRecursive && reads(cte.query, cte.name)) recursive(cte, scope) else execute(cte.query, scope)
            if (cte.columns != null) frame = renamed(frame, cte.columns, cte.position)
            scope = scope + (cte.name.lowercase() to frame)
        }
        return scope
    }

    /** The table [name]: a query of a WITH, one that a recursive query keeps ([EXACTLY]) or one registered; null if none. */
    private fun table(name: String, ctes: Map<String, AnyFrame>): AnyFrame? =
        ctes[name.lowercase()] ?: ctes[EXACTLY + name] ?: tables(name)?.anyFrame()

    /**
     * The rows of the [cte], which reads its own: those of the queries before its last UNION, then again and again what the
     * last query makes of the rows that came last, until there are none. With UNION instead of UNION ALL, a row that is
     * there already is left out.
     */
    private fun recursive(cte: Cte, ctes: Map<String, AnyFrame>): AnyFrame {
        var q = cte.query
        var scope = ctes
        fun readTooEarly(): Nothing = error("The recursive query ${cte.name} can read itself only after its last UNION", cte.position)
        // what is around it: the queries of a WITH of its own, and parentheses
        while (true) {
            val outer = q
            if (outer is With) {
                if (outer.ctes.any { reads(it.query, cte.name) }) readTooEarly()
                scope = within(outer, scope)
                q = outer.body
            } else if (outer is Compound && outer.terms.size == 1 && outer.orderBy.isEmpty() && outer.limit == null && outer.offset == null) {
                q = outer.terms[0]
            } else {
                break
            }
        }
        if (q is Compound && (q.orderBy.isNotEmpty() || q.limit != null || q.offset != null)) {
            error("ORDER BY, LIMIT and OFFSET are not supported in the recursive query ${cte.name}: give them to the query that reads it", cte.position)
        }
        if (q !is Compound || (q.operations.lastOrNull() != SetOperation.UNION && q.operations.lastOrNull() != SetOperation.UNION_ALL)) {
            error("The recursive query ${cte.name} needs a query for its first rows, then UNION or UNION ALL and one that reads ${cte.name}", cte.position)
        }
        if (q.terms.dropLast(1).any { reads(it, cte.name) }) readTooEarly()
        val start = if (q.terms.size == 2) q.terms[0] else Compound(q.terms.dropLast(1), q.operations.dropLast(1), emptyList(), null, null)
        val next = q.terms.last()
        val isDistinct = q.operations.last() == SetOperation.UNION
        val sources = LinkedHashMap<String, AnyFrame>()
        forEachTable(q, emptySet()) { name ->
            if (!name.equals(cte.name, ignoreCase = true)) table(name, scope)?.let { sources[if (name.lowercase() in scope) name.lowercase() else EXACTLY + name] = it }
        }
        val canChange = sources.values.any { it.canChange }
        val nullsOfSources = sources.mapValues { nullsOf(it.value) }
        var nullsOfResult: Set<String> = emptySet()
        return ComputedFrame(sources.values.distinct()) {
            try {
                // one of its own, as several threads can read the result
                val executor = SqlExecutor(query, tokens, tables)
                executor.isTrial = isTrial
                executor.mostPairs = MAXIMUM_PAIRS
                val (rows, nulls) = executor.repeated(cte, start, next, isDistinct, canChange, scope + sources.mapValues { (name, frame) -> with(executor) { StillFrame(frame).anyFrame().withNulls(nullsOfSources.getValue(name)) } })
                nullsOfResult = nulls
                rows
            } catch (e: SqlException) {
                throw e
            } catch (e: IllegalArgumentException) {
                // told with its position by the context
                if (e.message?.startsWith("Unknown column") == true) throw e
                error("The recursive query ${cte.name}: ${e.message}", cte.position)
            }
        }.also { it.rowCount }.anyFrame().withNulls(nullsOfResult)
    }

    /** The rows of the [cte], and its columns that are NULL whatever they are. If the tables that it reads [canChange], its classes do not follow their values. */
    private fun repeated(
        cte: Cte, start: Query, next: Query, isDistinct: Boolean, canChange: Boolean, ctes: Map<String, AnyFrame>,
    ): Pair<ColumnStoreDataFrame<Int, String>, Set<String>> {
        val seen = if (isDistinct) SeenRows() else null
        val parts = ArrayList<ColumnStoreDataFrame<Int, String>>()
        val nullsOfParts = ArrayList<Set<String>>()
        var count = 0L
        var bytes = 0L
        fun stop(): Nothing = error(
            "The recursive query ${cte.name} still has new rows after ${parts.size - 1} steps, $count in all" + (if (bytes > MAXIMUM_BYTES) ", some ${bytes / 1_000_000} MB" else "") +
                ", and is stopped: does it end? A condition on its rows ends it" + if (isDistinct) "" else ", and UNION instead of UNION ALL leaves out the rows that are there already", cte.position,
        )
        /** The rows [found] that are not there yet, none if there are too many. */
        fun add(found: AnyFrame): ColumnStoreDataFrame<Int, String> {
            // not copied first: they can be more than the memory holds
            val size = found.rowCount * found.columns().sumOf { widthOf(found.getColumnClass(it)) }
            if (found.rowCount > MAXIMUM_ROWS || size + (if (isDistinct) 0L else bytes) > MAXIMUM_BYTES) { count += found.rowCount; bytes += size; stop() }
            val store = found.toColumnStore().let { seen?.fresh(it) ?: it }
            count += store.rowCount
            bytes += bytes(store) + (if (isDistinct) 16L * store.rowCount else 0L)
            if (store.rowCount > 0 || parts.isEmpty()) {
                parts.add(store)
                nullsOfParts.add(nullsOf(found))
            }
            if (store.rowCount > 0 && (parts.size > MAXIMUM_STEPS || count > MAXIMUM_ROWS || bytes > MAXIMUM_BYTES)) stop()
            return store
        }
        val first = execute(start, ctes).let { if (cte.columns == null) it else renamed(it, cte.columns, cte.position) }
        var last = add(first)
        // those of the [first] rows stay, those of each step are forgotten with it
        val known = nulls.size
        val names = last.columns().toList()
        val scope = HashMap(ctes)
        fun step(rows: ColumnStoreDataFrame<Int, String>, nullsOfRows: Set<String>): AnyFrame {
            while (nulls.size > known) nulls.removeAt(nulls.size - 1)
            scope[cte.name.lowercase()] = StillFrame(rows.anyFrame(), canChange).anyFrame().withNulls(nullsOfRows)
            val found = execute(next, scope)
            if (found.columnCount != names.size) error("Each query of the recursive query ${cte.name} must have ${names.size} columns, not ${found.columnCount}", cte.position)
            return renamed(found, names, cte.position)
        }
        val (shapes, nullsOfShapes) = shapes(last, nullsOfParts[0], canChange, ::step)
        // one inside a query that is only checked: its rows can never end there
        if (isTrial) last = shapes[0]
        while (last.rowCount > 0) last = add(step(last, nullsOfParts.last()))
        // of the same classes however many steps there are
        val all = shapes + parts
        val types = commonTypes(all.map { it.anyFrame() }, nullsOfShapes + nullsOfParts, canChange)
        // and if of none, so also while there are only rows of one class
        if (canChange) for (name in names) if (name !in types && all.any { it.getColumnClass(name) != all[0].getColumnClass(name) }) types[name] = Any::class
        val typed = parts.map { part -> typed(part.anyFrame(), types) }
        return (if (typed.size == 1) typed[0] else typed.concat()).toColumnStore() to (nullsOfShapes + nullsOfParts).reduce { a, b -> a intersect b }
    }

    /**
     * Frames without rows, of the classes of the [first] rows and of those that a [step] gives for them, and again for those. The step is
     * so checked also when there are no rows to go on with. With the columns of each that are NULL whatever the rows, those of the first
     * rows [nullsOfFirst].
     */
    private fun shapes(
        first: ColumnStoreDataFrame<Int, String>, nullsOfFirst: Set<String>, canChange: Boolean, step: (ColumnStoreDataFrame<Int, String>, Set<String>) -> AnyFrame,
    ): Pair<List<ColumnStoreDataFrame<Int, String>>, List<Set<String>>> {
        val names = first.columns().toList()
        fun empty(classes: List<KClass<*>>) = ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, -1), names.mapIndexed { k, name -> name to DataColumnBuilder(classes[k], 0).build() })
        val shapes = arrayListOf(empty(names.map { first.getColumnClass(it) }))
        val nullsOfShapes = arrayListOf(nullsOfFirst)
        /** The classes that a step gives for a [shape], and its NULL columns: null if it does not fit. */
        fun classesOf(shape: ColumnStoreDataFrame<Int, String>, nullsOfShape: Set<String>): Pair<List<KClass<*>>, Set<String>>? = try {
            step(shape, nullsOfShape).let { found -> names.map { found.getColumnClass(it) } to nullsOf(found) }
        } catch (_: NoRows) {
            null
        } catch (e: SqlException) {
            // the classes of two steps together can be more than the query has to do with
            if (isGuessed || shapes.size > 1) null else throw e
        } catch (e: IllegalArgumentException) {
            if (isGuessed || shapes.size > 1) null else throw e
        }
        /**
         * Those of a step that does not fit columns of any values, such as one that calculates with them: the columns that are the same whether
         * these are whole numbers, decimals or texts keep their class, the others are of none.
         */
        fun guessed(shape: ColumnStoreDataFrame<Int, String>, nullsOfShape: Set<String>): Pair<List<KClass<*>>, Set<String>> {
            isGuessed = true
            val found = listOf(Int::class, Double::class, String::class).map { type ->
                guess = type
                classesOf(empty(names.map { name -> shape.getColumnClass(name).let { if (it == Any::class && name !in nullsOfShape) type else it } }), nullsOfShape)
            }
            guess = Any::class
            val fitting = found.filterNotNull()
            // not known: anything, if the tables can change
            if (fitting.size < 2) return (if (canChange) names.map { Any::class } else names.map { shape.getColumnClass(it) }) to emptySet()
            return names.indices.map { k -> fitting.mapTo(HashSet()) { it.first[k] }.singleOrNull() ?: Any::class } to fitting.map { it.second }.reduce { a, b -> a intersect b }
        }
        val before = isTrial
        isTrial = true
        try {
            var shape = shapes[0]
            var nullsOfShape = nullsOfFirst
            while (true) {
                isGuessed = false
                val (found, nullsOfFound) = classesOf(shape, nullsOfShape) ?: guessed(shape, nullsOfShape)
                shapes.add(empty(found))
                nullsOfShapes.add(nullsOfFound)
                val types = commonTypes(shapes.map { it.anyFrame() }, nullsOfShapes, canChange)
                val nullsOfAll = nullsOfShapes.reduce { a, b -> a intersect b }
                // of none if they differ, as at the end: so a column that takes it over in the next step is of none too
                val classes = names.map { name -> types[name] ?: shape.getColumnClass(name).let { type -> if (canChange && shapes.any { it.getColumnClass(name) != type }) Any::class else type } }
                if (classes == names.map { shape.getColumnClass(it) } && nullsOfAll == nullsOfShape) break
                shape = empty(classes)
                nullsOfShape = nullsOfAll
            }
        } finally {
            isTrial = before
        }
        return shapes to nullsOfShapes
    }

    /** The most rows of a join: fewer within a recursive query, which can make more and more. */
    private var mostPairs = Int.MAX_VALUE

    /** Whether a query is only checked, on a table without rows. */
    private var isTrial = false

    /** Whether a query that is only checked read the [shape] of what a table function gives. */
    private var isGuessed = false

    /** What the columns of any values of a table function without rows are taken for while a query is only checked. */
    private var guess: KClass<*> = Any::class

    /** A table function cannot say what it gives for a table without rows. */
    private class NoRows : RuntimeException()

    /** About how much memory the values of the [store] take; those of a dictionary, held once, no more than it. */
    private fun bytes(store: ColumnStoreDataFrame<Int, String>): Long = store.columns().sumOf { name ->
        val slice = store.columnSlice(name)!!
        val rows = store.rowCount
        when (val column = slice.column) {
            is DictionaryColumn<*> -> {
                var texts = 0L
                for (row in 0 until rows) texts += widthOf(slice[row])
                4L * rows + if (rows > column.dictionary.size) minOf(texts, column.dictionary.sumOf { widthOf(it) }) else texts
            }
            is ObjectColumn<*> -> (0 until rows).sumOf { widthOf(slice[it]) }
            else -> rows * widthOf(column.type)
        }
    }

    private fun widthOf(value: Any?): Long = if (value is String) 48L + value.length else 16L

    private fun widthOf(type: KClass<*>): Long = if (type == Int::class) 4 else if (type == Boolean::class) 1 else 8

    /** The [parts] of a set operation, their columns of the [commonTypes], so that equal numbers are equal. */
    private fun united(parts: List<AnyFrame>): List<AnyFrame> = commonTypes(parts).let { types -> parts.map { typed(it, types) } }

    /** The rows of [one] that a row of [other] matches (or, if not [matching], none), equal numbers of different classes the same. */
    private fun matchingRows(one: AnyFrame, other: AnyFrame, names: List<String>, matching: Boolean): AnyFrame = one.matchingRows(other, names, matching) { frame ->
        // where a side can hold numbers of any class, or is of another class by now, as that of a table function can be, those of both
        val matched = names.filterTo(HashSet()) { name -> one.getColumnClass(name).let { type -> other.getColumnClass(name).let { isOpenToNumbers(type) || isOpenToNumbers(it) || type != it } } }
        frame.anyFrame().withEqualNumbers(names, matched)
    }.anyFrame()

    private fun typed(part: AnyFrame, types: Map<String, KClass<*>>): AnyFrame {
        val other = types.filter { part.getColumnClass(it.key) != it.value }
        return if (other.isEmpty()) part else part.withTypes(other).anyFrame()
    }

    /**
     * The one class of each column that has several in the [parts], if there is one: see [commonType]. A NULL takes that of the others. Of
     * another column of no class (Any), the classes of its values count if they never change; else ([canChange], or that of the part) there
     * is none, as what is above, such as a join, is made for the class of now.
     */
    private fun commonTypes(parts: List<AnyFrame>, nulls: List<Set<String>> = parts.map { nullsOf(it) }, canChange: Boolean = false): HashMap<String, KClass<*>> {
        val types = HashMap<String, KClass<*>>()
        for (name in parts[0].columns()) {
            val declared = parts.mapTo(HashSet()) { it.getColumnClass(name) }
            if (declared.size == 1 && Any::class !in declared) continue
            val open = parts.filterIndexed { k, part -> part.getColumnClass(name) == Any::class && name !in nulls[k] }
            if (open.any { canChange || it.canChange }) continue
            val classes = HashSet(declared - Any::class)
            for (part in open) for (value in part.readValues(name)) if (value != null) classes.add(value::class)
            // a column of no class anywhere stays so, unless equal numbers in it would differ
            if (classes.size > 1 || declared.size > 1) commonType(classes)?.let { types[name] = it }
        }
        return types
    }

    /** The class for values of all the [classes]: numbers are whole (Long) or else Double; null if there is none. */
    private fun commonType(classes: Set<KClass<*>>): KClass<*>? = when {
        classes.size == 1 -> classes.single()
        classes.isEmpty() -> null
        WHOLE.containsAll(classes) -> Long::class
        classes.all { it in WHOLE || it == Double::class || it == Float::class } -> Double::class
        else -> null
    }

    /** Whether the query [q] reads the table [name], which none of its own WITH queries hides. */
    private fun reads(q: Query, name: String): Boolean {
        var isRead = false
        forEachTable(q, emptySet()) { if (it.equals(name, ignoreCase = true)) isRead = true }
        return isRead
    }

    /** Calls [action] with the name of each table that the query [q] reads, but those of its own WITH queries and the [hidden] ones. */
    private fun forEachTable(q: Query, hidden: Set<String>, action: (String) -> Unit) {
        when (q) {
            is With -> {
                var names = hidden
                for (cte in q.ctes) {
                    val own = names + cte.name.lowercase()
                    forEachTable(cte.query, if (q.isRecursive) own else names, action)
                    names = own
                }
                forEachTable(q.body, names, action)
            }
            is Compound -> for (term in q.terms) forEachTable(term, hidden, action)
            is Select -> q.from?.let { forEachTable(it, hidden, action) }
        }
    }

    private fun forEachTable(item: FromItem, hidden: Set<String>, action: (String) -> Unit) {
        when (item) {
            is FromItem.Table -> if (item.name.lowercase() !in hidden) action(item.name)
            is FromItem.Subquery -> forEachTable(item.query, hidden, action)
            is FromItem.Function -> for ((k, argument) in item.arguments.withIndex()) {
                if (argument.query != null) forEachTable(argument.query, hidden, action)
                else if (TableFunction.ALL[item.name.lowercase()]?.parameter(k, argument)?.kind == ArgumentKind.TABLE && argument.token.value.lowercase() !in hidden) action(argument.token.value)
            }
            is FromItem.Join -> {
                forEachTable(item.left, hidden, action)
                forEachTable(item.right, hidden, action)
            }
        }
    }

    /** The columns of the [frame] renamed to the [names], position by position. */
    private fun renamed(frame: AnyFrame, names: List<String>, position: Int): AnyFrame {
        val columns = frame.columns().toList()
        if (columns.size != names.size) error("${names.size} names for ${columns.size} columns", position)
        if (names.toSet().size != names.size) error("The same name twice among $names", position)
        val pairs = columns.indices.filter { columns[it] != names[it] }.map { columns[it] to names[it] }
        if (pairs.isEmpty()) return frame
        val nulls = nullsOf(frame)
        return frame.rename(*pairs.toTypedArray()).anyFrame().withNulls(columns.indices.filter { columns[it] in nulls }.mapTo(HashSet()) { names[it] })
    }

    // ---- FROM ------------------------------------------------------------------------------------------------------

    private fun relation(item: FromItem, ctes: Map<String, AnyFrame>): Relation = when (item) {
        is FromItem.Table -> {
            val frame = table(item.name, ctes) ?: error("Unknown table '${item.name}'", item.position)
            val qualifier = item.alias ?: item.name
            val nulls = nullsOf(frame)
            Relation(frame, frame.columns().map { RelColumn(qualifier, it, it, isNull = it in nulls) })
        }
        is FromItem.Subquery -> {
            val frame = execute(item.query, ctes)
            val nulls = nullsOf(frame)
            Relation(frame, frame.columns().map { RelColumn(item.alias, it, it, isNull = it in nulls) })
        }
        is FromItem.Function -> {
            val frame = function(item, ctes)
            val qualifier = item.alias ?: item.name
            val nulls = nullsOf(frame)
            Relation(frame, frame.columns().map { RelColumn(qualifier, it, it, isNull = it in nulls) })
        }
        is FromItem.Join -> join(item, ctes)
    }

    /** An error if there are too many pairs of a row of the [left] and one of the [right], before they are made. */
    private fun checkPairs(left: AnyFrame, right: AnyFrame, position: Int) {
        val pairs = left.rowCount.toLong() * right.rowCount
        if (pairs > mostPairs) error("Each row of the left with each of the right would be $pairs rows, too many: give a column of each in JOIN … ON", position)
    }

    /** What the table function of the [item] gives: see [TableFunction]. */
    private fun function(item: FromItem.Function, ctes: Map<String, AnyFrame>): AnyFrame {
        val function = TableFunction.ALL[item.name.lowercase()]
            ?: error("Unknown table function '${item.name}'; there are ${TableFunction.ALL.keys.sorted().joinToString()}", item.position)
        val given = LinkedHashMap<Parameter, Argument>()
        for ((k, argument) in item.arguments.withIndex()) {
            val position = argument.position
            val parameter = if (argument.name == null) {
                if (given.size < k || item.arguments.take(k).any { it.name != null }) error("The arguments without a name come first: ${function.signature}", position)
                function.parameter(k, argument) ?: error("Too many arguments without a name: ${function.signature}", position)
            } else {
                function.parameter(k, argument) ?: error("No parameter '${argument.name}': ${function.signature}", position)
            }
            if (given.put(parameter, argument) != null) error("The argument ${parameter.name} is there twice", position)
        }
        val values = HashMap<String, Any>()
        // the tables first, as the columns are theirs
        for (parameter in function.parameters.sortedBy { it.kind }) {
            val argument = given[parameter]
            if (argument == null) {
                if (parameter.isRequired) error("The argument ${parameter.name} is missing: ${function.signature}", item.position)
                continue
            }
            values[parameter.name] = value(parameter, argument, values, ctes)
        }
        @Suppress("UNCHECKED_CAST")
        (values[function.keeps] as AnyFrame?)?.let { frame ->
            val taken = frame.columns().firstOrNull { column -> function.adds.any { it.first.equals(column, ignoreCase = true) } }
            if (taken != null) error("The ${function.keeps} have a column '$taken' already, which ${function.name} adds: give a query without it, or under another name", item.position)
        }
        try {
            // read now, so that what does not fit is told here
            val result = if (isTrial) try {
                function.run(Arguments(values) { throw NoRows() }).also { it.rowCount }
            } catch (_: NoRows) {
                shape(function, values)
            } catch (_: IllegalArgumentException) {
                shape(function, values)
            } catch (_: IllegalStateException) {
                shape(function, values)
            } else function.run(Arguments(values) { error("${function.name}: $it", item.position) }).also { it.rowCount }
            // the columns of the table given are there as they are
            @Suppress("UNCHECKED_CAST")
            val nullsOfResult = (values[function.keeps] as AnyFrame?)?.let { nullsOf(it) } ?: emptySet()
            if (isTrial && guess != Any::class && result.rowCount == 0) {
                return empty(result.columns().map { name -> name to result.getColumnClass(name).let { if (it == Any::class && name !in nullsOfResult) guess else it } }).withNulls(nullsOfResult)
            }
            return result.withNulls(nullsOfResult)
        } catch (e: SqlException) {
            throw e
        } catch (e: ArgumentException) {
            error("${function.name}: ${e.message}", given.entries.first { it.key.name == e.parameter }.value.position)
        } catch (e: IllegalArgumentException) {
            error("${function.name}: ${e.message}", item.position)
        } catch (e: IllegalStateException) {
            // keys that are missing or there twice, links that go round in a circle
            error("${function.name}: ${e.message}", item.position)
        }
    }

    private fun empty(columns: List<Pair<String, KClass<*>>>): AnyFrame =
        ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, -1), columns.map { (name, type) -> name to DataColumnBuilder(type, 0).build() }).anyFrame()

    /** The columns that the [function] gives, without rows, while it cannot run: there is no node of a key among its arguments yet, or its table does not fit. */
    @Suppress("UNCHECKED_CAST")
    private fun shape(function: TableFunction, values: Map<String, Any>): AnyFrame {
        isGuessed = true
        val kept = values[function.keeps] as AnyFrame?
        val rows = values["rows"] as AnyFrame?
        if (rows != null) {
            val key = rows.getColumnClass((values["name"] ?: values["id"]) as String)
            return empty((kept?.columns()?.map { it to kept.getColumnClass(it) } ?: emptyList()) + function.adds.map { (name, type) -> name to (type ?: key) })
        }
        val links = values["links"] as AnyFrame
        val ends = listOf(values["from"], values["to"]).map { it as String }
        // that of a node follows the values
        val node = ends.mapTo(HashSet()) { links.getColumnClass(it) }.singleOrNull() ?: Any::class
        val columns = kept?.columns()?.map { it to if (kept === links && it in ends) node else kept.getColumnClass(it) } ?: listOf(TableFunction.NODE to node)
        return empty(columns + function.adds.map { (name, type) -> name to (type ?: node) })
    }

    /** The value of the [argument], of the kind that the [parameter] takes; the [values] have the tables already. */
    private fun value(parameter: Parameter, argument: Argument, values: Map<String, Any>, ctes: Map<String, AnyFrame>): Any {
        val t = argument.token
        fun unfit(): Nothing = error("The argument ${parameter.name} is ${parameter.kind.description}, not ${if (argument.query != null) "a query" else if (argument.negative) "'-${t.text}'" else t.describe()}", argument.position)
        val isName = argument.query == null && (t.type == SqlTokenType.WORD || t.type == SqlTokenType.QUOTED || t.type == SqlTokenType.STRING)
        fun number(): Double = if (argument.query == null && t.type == SqlTokenType.NUMBER) t.text.toDouble() * (if (argument.negative) -1 else 1) else unfit()
        return when (parameter.kind) {
            ArgumentKind.TABLE -> when {
                argument.query != null -> execute(argument.query, ctes)
                isName -> table(t.value, ctes) ?: error("Unknown table '${t.value}'", t)
                else -> unfit()
            }
            ArgumentKind.COLUMN -> {
                if (!isName) unfit()
                @Suppress("UNCHECKED_CAST")
                val frame = values[parameter.of] as AnyFrame? ?: error("The argument ${parameter.name} needs ${parameter.of}", t)
                val relation = Relation(frame, frame.columns().map { RelColumn(null, it, it) })
                resolve(relation, null, t.value, t.position) ?: unknownColumn(relation, null, t.value, t.position)
            }
            ArgumentKind.KEY -> when {
                argument.query == null && t.type == SqlTokenType.STRING -> t.value
                else -> number().let { NumberKey(if (argument.negative) "-${t.text}" else t.text) }
            }
            ArgumentKind.TEXT -> if (argument.query == null && t.type == SqlTokenType.STRING) t.value else unfit()
            ArgumentKind.NUMBER -> number()
            ArgumentKind.COUNT -> number().let { v -> if (v >= 1 && v <= Int.MAX_VALUE && v == v.toInt().toDouble()) v.toInt() else unfit() }
            ArgumentKind.FLAG -> if (argument.query == null && t.isWord("TRUE")) true else if (argument.query == null && t.isWord("FALSE")) false else unfit()
        }
    }

    private fun join(item: FromItem.Join, ctes: Map<String, AnyFrame>): Relation {
        val left = relation(item.left, ctes)
        var right = relation(item.right, ctes)
        // the columns of the right with a name of the left renamed
        val taken = HashSet(left.frame.columns().toList())
        val renames = LinkedHashMap<String, String>()
        for (c in right.frame.columns()) {
            if (c in taken) {
                val qualifier = right.columns.firstOrNull { it.actual == c }?.qualifier ?: "right"
                var name = "$c:$qualifier"
                var k = 1
                while (name in taken || right.frame.columnIndex.contains(name)) name = "$c:$qualifier${k++}"
                renames[c] = name
                taken.add(name)
            }
        }
        if (renames.isNotEmpty()) {
            right = Relation(right.frame.rename(*renames.map { it.key to it.value }.toTypedArray()).anyFrame(), right.columns.map { it.with(actual = renames[it.actual] ?: it.actual) })
        }

        val type = item.type
        if (type == JoinKind.CROSS || (item.on == null && item.using == null)) {
            val l = fresh("one")
            val r = fresh("one")
            checkPairs(left.frame, right.frame, item.position)
            val joined = left.frame.addExpression(l, "1").join(right.frame.addExpression(r, "1"), JoinType.INNER) { l match r }.withAtMost(mostPairs).anyFrame()
            return Relation(joined, left.columns + right.columns)
        }

        // the pairs of key columns (left, right), and the conditions of the ON that are not equalities of the two sides
        val pairs = ArrayList<Pair<Span, Span>>()
        val residual = ArrayList<Span>()
        val using = item.using
        if (using != null) {
            for ((name, position) in using) {
                if (resolve(left, null, name, position) == null) error("Column '$name' of USING is not in the left table", position)
                if (resolve(right, null, name, position) == null) error("Column '$name' of USING is not in the right table", position)
            }
        } else {
            val on = unbracketed(item.on!!)
            if (hasAggregate(on)) error("Aggregate functions are not allowed in ON", tokens[on.start].position)
            // the conditions joined by AND at the top (all of it as one if an OR is there too)
            val conjuncts = if (split(on.start, on.end, "OR", true).size > 1) listOf(on) else split(on.start, on.end, "AND", true)
            for (conjunct in conjuncts) {
                val sides = equalSides(unbracketed(conjunct))
                val pair = sides?.let { (a, b) ->
                    when {
                        refersOnlyTo(a, left) && refersOnlyTo(b, right) -> a to b
                        refersOnlyTo(a, right) && refersOnlyTo(b, left) -> b to a
                        else -> null
                    }
                }
                if (pair != null) pairs.add(pair) else residual.add(conjunct)
            }
        }
        if (residual.isNotEmpty() && type != JoinKind.INNER) {
            error("The ON of a ${type.name} JOIN can only have equalities of a column of each side, joined by AND", tokens[residual[0].start].position)
        }

        // the key columns: computed on their side where an expression
        var leftFrame = left.frame
        var rightFrame = right.frame
        val leftKeys = ArrayList<String>()
        val rightKeys = ArrayList<String>()
        if (using != null) {
            for ((name, position) in using) {
                leftKeys.add(resolve(left, null, name, position)!!)
                rightKeys.add(resolve(right, null, name, position)!!)
            }
        }
        for ((a, b) in pairs) {
            val l = translate(a, Ctx(left, "ON"), logical = true)
            leftKeys.add(l.bare ?: fresh("k").also { leftFrame = leftFrame.addExpression(it, l.text) })
            val r = translate(b, Ctx(right, "ON"), logical = true)
            rightKeys.add(r.bare ?: fresh("k").also { rightFrame = rightFrame.addExpression(it, r.text) })
        }
        if (leftKeys.isEmpty()) {
            // an INNER JOIN on conditions that are not equalities: all the pairs, filtered
            checkPairs(leftFrame, rightFrame, item.position)
            val l = fresh("one")
            val r = fresh("one")
            leftFrame = leftFrame.addExpression(l, "1")
            rightFrame = rightFrame.addExpression(r, "1")
            leftKeys.add(l)
            rightKeys.add(r)
        }
        // the keys the join merges are copies where the columns of their side must stay as they are (null where no row
        // of that side matches): the right ones in a LEFT JOIN, the left ones in a RIGHT JOIN, both in a FULL JOIN
        // and those of numbers of two classes, which are matched as one
        val common = leftKeys.indices.map { k ->
            val classes = setOf(leftFrame.getColumnClass(leftKeys[k]), rightFrame.getColumnClass(rightKeys[k]))
            // integers of both classes are matched as they are, if one key
            val isMatched = classes.size == 1 || (leftKeys.size == 1 && classes == setOf(Int::class, Long::class) && (type == JoinKind.INNER || type == JoinKind.LEFT))
            // dates, times and texts as times of one class
            commonTime(classes, hasTimes = true) ?: when {
                // the numbers of a column of no class: each by its value
                classes.any { isOpenToNumbers(it) } -> if (classes.all { it in NUMBERS || RangeOrder.isOpen(it) }) Number::class else null
                isMatched -> null
                else -> commonType(classes)
            }
        }
        // and those that can hold a -0.0, matched as 0.0
        fun isCopied(i: Int) = common[i] != null || mayHoldDoubles(leftFrame.getColumnClass(leftKeys[i])) || mayHoldDoubles(rightFrame.getColumnClass(rightKeys[i]))
        val copied = leftKeys.indices.map { isCopied(it) }
        val ofOneClass = leftKeys.indices.map { leftFrame.getColumnClass(leftKeys[it]) == rightFrame.getColumnClass(rightKeys[it]) }
        // of columns of no one type, dates and times are matched as in a condition: not in USING, which shows the copies
        val usingKeys = using?.size ?: 0
        val leftMatch = leftKeys.mapIndexed { i, k -> if (copied[i] || type == JoinKind.RIGHT || type == JoinKind.FULL) fresh("k").also { leftFrame = copy(leftFrame, k, it, common[i], isKey = true, timesToo = i >= usingKeys) } else k }
        // and the right one of a RIGHT JOIN that the merged column shows, as the join drops those it matches
        val rightMatch = rightKeys.mapIndexed { i, k -> if (copied[i] || type == JoinKind.LEFT || type == JoinKind.FULL || (type == JoinKind.RIGHT && !ofOneClass[i])) fresh("k").also { rightFrame = copy(rightFrame, k, it, common[i], isKey = true, timesToo = i >= usingKeys) } else k }
        val joinType = when (type) {
            JoinKind.LEFT -> JoinType.LEFT
            JoinKind.RIGHT -> JoinType.RIGHT
            JoinKind.FULL -> JoinType.FULL
            else -> JoinType.INNER
        }
        var joined = leftFrame.join(rightFrame, joinType) { for (k in leftMatch.indices) leftMatch[k] match rightMatch[k] }.withAtMost(mostPairs).anyFrame()
        // the right columns the join drops (the keys matched on) read from the merged ones
        val merged = rightMatch.indices.associate { rightMatch[it] to leftMatch[it] }
        val usingNames = using?.map { it.first } ?: emptyList()
        fun usingIndex(c: RelColumn, keys: List<String>): Int =
            // not a column of one side of an earlier USING, which the merged one may be
            if (c.qualifiedOnly) -1 else usingNames.indices.firstOrNull { usingNames[it].equals(c.name, ignoreCase = true) && keys[it] == c.actual } ?: -1
        // the merged column of a key whose copy, to match it, has other values, or whose sides are of classes that have none in common: the
        // value of the left side, or of the right (one of several classes of numbers is that of the copy, of one, for its groups)
        fun shown(k: Int): String = when (type) {
            JoinKind.RIGHT -> rightKeys[k]
            JoinKind.FULL -> fresh("k").also { name ->
                val type = if (ofOneClass[k]) leftFrame.getColumnClass(leftKeys[k]) else Any::class
                joined = joined.withComputedColumn(name, type) { df ->
                    val l = df.readValues(leftKeys[k])
                    val r = df.readValues(rightKeys[k])
                    DataColumnBuilder(type, df.rowCount, lenient = true).apply { for (i in l.indices) add(l[i] ?: r[i]) }.build()
                }.anyFrame()
            }
            else -> leftKeys[k]
        }
        val columns = ArrayList<RelColumn>()
        for (c in left.columns) {
            val k = usingIndex(c, leftKeys)
            if (k < 0) columns.add(c) else {
                // USING: the column merged from both under the name, those of each side only with their qualifier
                val isNull = c.isNull && right.columns.any { it.actual == rightKeys[k] && it.isNull }
                // times as on their side, in a FULL JOIN of one class if all are times
                val isOfCopy = common[k] != null && (common[k] !in TIME_CLASSES || (type == JoinKind.FULL && leftFrame.getColumnClass(leftKeys[k]) in TIME_CLASSES && rightFrame.getColumnClass(rightKeys[k]) in TIME_CLASSES))
                columns.add(RelColumn(null, c.name, if (!isOfCopy && (copied[k] || !ofOneClass[k])) shown(k) else leftMatch[k], isNull = isNull))
                columns.add(c.with(star = false, qualifiedOnly = true))
            }
        }
        for (c in right.columns) {
            val k = usingIndex(c, rightKeys)
            val mapped = merged[c.actual]?.let { c.with(actual = it) } ?: c
            columns.add(if (k < 0) mapped else mapped.with(star = false, qualifiedOnly = true))
        }
        var relation = Relation(joined, columns)
        for (condition in residual) {
            joined = joined.filter(translate(condition, Ctx(relation, "ON"), condition = true).text).anyFrame()
            relation = Relation(joined, columns)
        }
        return relation
    }

    /** Whether the [span] names columns, all of the relation [rel]. */
    private fun refersOnlyTo(span: Span, rel: Relation): Boolean = try {
        translate(span, Ctx(rel, "ON"), logical = true).references > 0
    } catch (e: SqlException) {
        false
    }

    /**
     * The [frame] with a copy of its column [from] as [to], its numbers of the class [type] if there is one: of Number, each as the one
     * that stands for all of its value ([exactly]); of a date or time, each as one of that class ([asTime]). Its zeros without a sign if
     * it [isKey] of a join. The dates and times among the values of Number as instants if [timesToo].
     */
    private fun copy(frame: AnyFrame, from: String, to: String, type: KClass<*>? = null, isKey: Boolean = false, timesToo: Boolean = false): AnyFrame =
        if (type == Number::class) frame.withComputedColumn(to, Any::class) { df ->
            DataColumnBuilder(Any::class, df.rowCount, lenient = true).apply { for (v in df.readValues(from)) add((if (timesToo) TemporalColumns.toInstant(v) else null) ?: exactly(v)) }.build()
        }.anyFrame()
        else if (type in TIME_CLASSES) {
            // the texts of a column of no class stay texts
            val isOpen = RangeOrder.isOpen(frame.getColumnClass(from))
            val into = if (isOpen) Any::class else type!!
            frame.withComputedColumn(to, into) { df ->
                DataColumnBuilder(into, df.rowCount, lenient = true).apply { for (v in df.readValues(from)) add(if (isOpen && v is String) v else asTime(v, type!!)) }.build()
            }.anyFrame()
        }
        else frame.withComputedColumn(to, type ?: frame.getColumnClass(from)) { source ->
            val df = if (isKey) source.anyFrame().withEqualNumbers(listOf(from)) else source
            (if (type == null) df.columnSlice(from)?.toDataColumn() else null) ?: DataColumnBuilder(type ?: df.getColumnClass(from), df.rowCount, lenient = true).apply {
                for (v in df.readValues(from)) add(v)
            }.build()
        }.anyFrame()

    // ---- SELECT ----------------------------------------------------------------------------------------------------

    /** An item of the SELECT: its expression (null for a column of `*`), its name, the column of its values. */
    private class Item(val span: Span?, val name: String, var column: String?, val aliased: Boolean, val position: Int)

    private fun select(s: Select, ctes: Map<String, AnyFrame>): AnyFrame {
        val rel = s.from?.let { relation(it, ctes) } ?: oneRow()
        var frame = rel.frame
        if (s.where != null) {
            if (hasAggregate(s.where)) error("Aggregate functions are not allowed in WHERE", tokens[s.where.start].position)
            frame = frame.filter(translate(s.where, Ctx(rel, "WHERE"), condition = true).text).anyFrame()
        }
        val items = ArrayList<Item>()
        for (item in s.items) when (item) {
            is SelectItem.Star -> {
                val columns = rel.columns.filter { it.star && (item.qualifier == null || it.qualifier.equals(item.qualifier, ignoreCase = true)) }
                if (item.qualifier != null && rel.columns.none { it.qualifier.equals(item.qualifier, ignoreCase = true) }) error("Unknown table '${item.qualifier}'", item.position)
                if (columns.isEmpty() && s.from == null) error("SELECT * needs a FROM", item.position)
                for (c in columns) items.add(Item(null, c.name, c.actual, false, item.position))
            }
            is SelectItem.Expr -> items.add(Item(item.span, item.alias ?: defaultName(item.span), null, item.alias != null, tokens[item.span.start].position))
        }
        // the columns of the frame that are NULL whatever the rows
        val nullColumns = rel.columns.filter { it.isNull }.mapTo(HashSet()) { it.actual }
        fun noted(column: String, t: Translated) = column.also { if (isNull(t.text, nullColumns)) nullColumns.add(it) }
        val aggregated = s.groupBy.isNotEmpty() || s.having != null ||
            items.any { it.span != null && hasAggregate(it.span) } || s.orderBy.any { hasAggregate(it.span) }

        val orderColumns: List<String?>
        if (!aggregated) {
            for (item in items) {
                val span = item.span ?: continue
                val t = translate(span, Ctx(rel, "SELECT"))
                item.column = t.bare ?: noted(fresh("s"), t).also { frame = frame.addExpression(it, t.text) }
            }
            val aliases = aliases(items)
            orderColumns = s.orderBy.map { o ->
                orderTarget(o, items, rel)?.let { items[it].column } ?: run {
                    if (s.distinct) error("With SELECT DISTINCT, ORDER BY expressions must be in the SELECT", tokens[o.span.start].position)
                    val t = translate(o.span, Ctx(rel, "ORDER BY", aliases = aliases) { frame.getColumnClass(it) })
                    t.bare ?: fresh("o").also { frame = frame.addExpression(it, t.text) }
                }
            }
        } else {
            // the GROUP BY keys as columns of the rows grouped
            var source = frame
            val keys = ArrayList<GroupKey>()
            for (g in s.groupBy) {
                val (span, itemColumn) = groupSpan(g, items, rel)
                val key = if (span == null) {
                    GroupKey(listOf("c:$itemColumn"), itemColumn!!, simple = true, atomic = true)
                } else {
                    if (hasAggregate(span)) error("Aggregate functions are not allowed in GROUP BY", tokens[span.start].position)
                    val t = translate(span, Ctx(rel, "GROUP BY"), logical = true)
                    val column = t.bare ?: noted(fresh("g"), t).also { source = source.addExpression(it, t.text) }
                    val inner = unbracketed(span)
                    GroupKey(norms(rel, inner), column, simple = t.bare != null, atomic = isAtomic(inner), level = levelOf(inner))
                }
                if (keys.none { it.column == key.column }) keys.add(key)
            }
            val agg = AggState(source, keys)
            val pending = ArrayList<Pair<String, String>>()
            for (item in items) {
                val span = item.span
                if (span == null) {
                    if (keys.none { it.simple && it.column == item.column }) error("Column '${item.name}' of * must be in the GROUP BY", item.position)
                    continue
                }
                val t = translate(span, Ctx(rel, "SELECT", agg))
                item.column = t.bare ?: fresh("s").also { pending.add(it to t.text) }
            }
            val aliases = aliases(items)
            fun typeOfItem(column: String) = pending.firstOrNull { it.first == column }?.let { typeOf(it.second, Ctx(rel, "SELECT", agg)) } ?: Any::class
            val having = s.having?.let { translate(it, Ctx(rel, "HAVING", agg, aliases, ::typeOfItem), condition = true).text }
            val order = s.orderBy.map { o ->
                orderTarget(o, items, rel)?.let { items[it].column!! to null } ?: run {
                    if (s.distinct) error("With SELECT DISTINCT, ORDER BY expressions must be in the SELECT", tokens[o.span.start].position)
                    val t = translate(o.span, Ctx(rel, "ORDER BY", agg, aliases, ::typeOfItem))
                    (t.bare ?: fresh("o")) to (if (t.bare == null) t.text else null)
                }
            }
            frame = aggregateFrame(agg.source, keys.map { it.column }, agg.specs)
            for ((text, column) in agg.argumentColumns) if (isNull(text, nullColumns)) nullColumns.add(column)
            for (spec in agg.specs) if (spec.kind in PICKED && spec.column in nullColumns) nullColumns.add(spec.into)
            for ((column, text) in pending) {
                frame = frame.addExpression(column, text)
                if (isNull(text, nullColumns)) nullColumns.add(column)
            }
            for ((column, text) in order) if (text != null) frame = frame.addExpression(column, text)
            if (having != null) frame = frame.filter(having).anyFrame()
            orderColumns = order.map { it.first }
        }

        // ORDER BY, then the items under their names (ordered after a DISTINCT)
        val names = outputNames(items)
        if (!s.distinct) {
            frame = sort(frame, orderColumns, s.orderBy)
            frame = project(frame, items, names)
        } else {
            val byItem = orderColumns.map { c -> names[items.indexOfFirst { it.column == c }] }
            frame = project(frame, items, names).distinctRows()
            frame = sort(frame, byItem, s.orderBy)
        }
        return limit(frame, s.limit, s.offset).withNulls(items.indices.filter { items[it].column in nullColumns }.mapTo(HashSet()) { names[it] })
    }

    /** Whether the expression [text] is NULL whatever the row, as the columns [nulls] are. */
    private fun isNull(text: String, nulls: Set<String>): Boolean = ("NULL" in text || nulls.isNotEmpty()) && isNull(ExpressionParser.parse(text), nulls)

    private fun isNull(e: Expression, nulls: Set<String>): Boolean = when (e) {
        is TypedNull -> true
        is ObjectLiteral -> e.value == null
        is ColumnExpression -> e.columnName in nulls
        is IfExpression -> isNull(e.thenExpression, nulls) && isNull(e.elseExpression, nulls)
        is FunctionExpression -> when (e.name) {
            "COALESCE", "GREATEST", "LEAST" -> e.parameters.all { isNull(it, nulls) }
            "NULLIF" -> isNull(e.param(0), nulls)
            else -> false
        }
        else -> false
    }

    private fun aliases(items: List<Item>): Map<String, String> {
        val map = HashMap<String, String>()
        for (item in items) if (item.aliased && item.name.lowercase() !in map) map[item.name.lowercase()] = item.column!!
        return map
    }

    private fun defaultName(span: Span): String {
        val n = span.end - span.start
        val first = tokens[span.start]
        if (n == 1 && (first.type == SqlTokenType.WORD || first.type == SqlTokenType.QUOTED)) return first.value
        if (n == 3 && tokens[span.start + 1].isSymbol(".") && tokens[span.start + 2].type.let { it == SqlTokenType.WORD || it == SqlTokenType.QUOTED }) {
            return tokens[span.start + 2].value
        }
        return source(span)
    }

    /** The item an ORDER BY names: by its position, its alias or its expression; null if none. */
    private fun orderTarget(o: OrderItem, items: List<Item>, rel: Relation): Int? {
        val span = o.span
        val first = tokens[span.start]
        if (span.end - span.start == 1 && first.type == SqlTokenType.NUMBER) {
            val k = first.text.toIntOrNull() ?: error("Not a position in the SELECT: ${first.text}", first)
            if (k < 1 || k > items.size) error("ORDER BY $k: the SELECT has ${items.size} items", first)
            return k - 1
        }
        if (span.end - span.start == 1 && (first.type == SqlTokenType.WORD || first.type == SqlTokenType.QUOTED)) {
            val k = items.indexOfFirst { it.aliased && it.name.equals(first.value, ignoreCase = true) }
            if (k >= 0) return k
        }
        val norms = norms(rel, span)
        val k = items.indexOfFirst { it.span != null && norms(rel, it.span) == norms }
        return if (k >= 0) k else null
    }

    /** A GROUP BY item: its expression, or the column of an item of the SELECT (by position or alias). */
    private fun groupSpan(g: Span, items: List<Item>, rel: Relation): Pair<Span?, String?> {
        val first = tokens[g.start]
        if (g.end - g.start == 1 && first.type == SqlTokenType.NUMBER) {
            val k = first.text.toIntOrNull() ?: error("Not a position in the SELECT: ${first.text}", first)
            if (k < 1 || k > items.size) error("GROUP BY $k: the SELECT has ${items.size} items", first)
            val item = items[k - 1]
            return if (item.span == null) null to item.column else item.span to null
        }
        if (g.end - g.start == 1 && (first.type == SqlTokenType.WORD || first.type == SqlTokenType.QUOTED) && resolve(rel, null, first.value, first.position) == null) {
            val item = items.firstOrNull { it.aliased && it.name.equals(first.value, ignoreCase = true) }
            if (item?.span != null) return item.span to null
        }
        return g to null
    }

    /** Unique names for the items: a name met again gets _1, _2… */
    private fun outputNames(items: List<Item>): List<String> {
        val used = HashSet<String>()
        return items.map { item ->
            var name = item.name
            var k = 1
            while (!used.add(name)) name = "${item.name}_${k++}"
            name
        }
    }

    /** The columns of the [items] under the [names], in their order. */
    private fun project(frame: AnyFrame, items: List<Item>, names: List<String>): AnyFrame {
        var f = frame
        val used = HashSet<String>()
        val sources = items.map { item ->
            val c = item.column!!
            if (used.add(c)) c else fresh("c").also { f = copy(f, c, it); used.add(it) }
        }
        f = f.select(sources).anyFrame()
        val renames = sources.indices.filter { sources[it] != names[it] }.map { sources[it] to names[it] }
        return if (renames.isEmpty()) f else f.rename(*renames.toTypedArray()).anyFrame()
    }

    private fun sort(frame: AnyFrame, columns: List<String?>, order: List<OrderItem>): AnyFrame {
        if (columns.isEmpty()) return frame
        val keys = columns.map { it!! }
        val descending = order.map { it.descending }
        val nullsFirst = order.map { it.nullsFirst }
        return frame.filterRows { df -> df.withEqualNumbers(keys).sortedAddresses(keys, descending, nullsFirst) }.anyFrame()
    }

    private fun limit(frame: AnyFrame, limit: Long?, offset: Long?): AnyFrame {
        var f = frame
        if (offset != null && offset > 0) f = f.drop(minOf(offset, Int.MAX_VALUE.toLong()).toInt()).anyFrame()
        if (limit != null && limit < Int.MAX_VALUE) f = f.take(limit.toInt()).anyFrame()
        return f
    }

    // ---- UNION, EXCEPT, INTERSECT ------------------------------------------------------------------------------------

    private fun compound(q: Compound, ctes: Map<String, AnyFrame>): AnyFrame {
        val frames = q.terms.map { execute(it, ctes) }
        val names = frames[0].columns().toList()
        var result = frames[0]
        var pendingUnion = ArrayList<AnyFrame>()
        fun flush() {
            if (pendingUnion.isNotEmpty()) {
                val parts = listOf(result) + pendingUnion
                result = united(parts).concat().anyFrame().withNulls(names.filterTo(HashSet()) { name -> parts.all { name in nullsOf(it) } })
                pendingUnion = ArrayList()
            }
        }
        for (k in 1 until frames.size) {
            val other = frames[k]
            if (other.columnCount != names.size) {
                error("Each query of a ${q.operations[k - 1].name.replace('_', ' ')} must have ${names.size} columns, not ${other.columnCount}", tokens.firstOrNull()?.position ?: 0)
            }
            val aligned = renamed(other, names, 0)
            when (q.operations[k - 1]) {
                SetOperation.UNION_ALL -> pendingUnion.add(aligned)
                SetOperation.UNION -> {
                    pendingUnion.add(aligned)
                    flush()
                    val nulls = nullsOf(result)
                    result = result.distinctRows().withNulls(nulls)
                }
                SetOperation.EXCEPT -> {
                    flush()
                    result = united(listOf(result, aligned)).let { (one, other) -> matchingRows(one.distinctRows(), other, names, matching = false) }.withNulls(nullsOf(result))
                }
                SetOperation.INTERSECT -> {
                    flush()
                    result = united(listOf(result, aligned)).let { (one, other) -> matchingRows(one.distinctRows(), other, names, matching = true) }.withNulls(nullsOf(result) + nullsOf(aligned))
                }
            }
        }
        flush()
        val nulls = nullsOf(result)
        if (q.orderBy.isNotEmpty()) {
            val rel = Relation(result, names.map { RelColumn(null, it, it) })
            var frame = result
            val columns = q.orderBy.map { o ->
                val first = tokens[o.span.start]
                if (o.span.end - o.span.start == 1 && first.type == SqlTokenType.NUMBER) {
                    val k = first.text.toIntOrNull() ?: error("Not a position: ${first.text}", first)
                    if (k < 1 || k > names.size) error("ORDER BY $k: the query has ${names.size} columns", first)
                    names[k - 1]
                } else {
                    val t = translate(o.span, Ctx(rel, "ORDER BY"))
                    t.bare ?: fresh("o").also { frame = frame.addExpression(it, t.text) }
                }
            }
            frame = sort(frame, columns, q.orderBy)
            result = if (frame.columnCount != names.size) frame.select(names).anyFrame() else frame
        }
        return limit(result, q.limit, q.offset).withNulls(nulls)
    }

    private companion object {
        /** So many steps that a series of dates or a very deep hierarchy ends before, and few enough to stop a query that does not. */
        const val MAXIMUM_STEPS = 100_000

        /** The aggregates that give one of the values. */
        val PICKED = setOf(AggKind.MIN, AggKind.MAX, AggKind.FIRST, AggKind.LAST)
        const val MAXIMUM_ROWS = 50_000_000L

        /** Texts that get longer with each step, and many columns, fill the memory long before the other two limits. */
        const val MAXIMUM_BYTES = 1_000_000_000L

        /** Of a join within a step, whose rows a condition can still leave out: two numbers for each. */
        const val MAXIMUM_PAIRS = 200_000_000

        /** Before the name of a table that a recursive query keeps, in its own spelling: two names can differ by case only. */
        const val EXACTLY = "\u0000"

        val WHOLE = setOf<KClass<*>>(Long::class, Int::class, Short::class, Byte::class)
    }
}
