/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.collection.UniversalComparator
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass
import org.molap.platform.sharedLazy

/*
 * The operations of Kotlin DataFrame on molap's data frames, by the same names (select, remove, rename, filter, sortBy,
 * distinct, take, drop, add, concat, innerJoin, leftJoin). Each returns a view: nothing is copied, the values are read
 * from the data frames it is made of, and it follows their changes (computing again its rows or columns, and telling
 * its own listeners). materialize() copies a view into memory (detached), cache() too but copies it again after a change.
 */

// ---------------------------------------------------------------------------------------------------------------------
// Columns

/**
 * Some columns of a data frame, in order, chosen by a [ColumnsSelector].
 *
 * @author Luc Girardin
 */
class ColumnSet<C>(val columns: List<C>) {
    /** These columns then the [other] ones not already in. */
    infix fun and(other: ColumnSet<C>): ColumnSet<C> = ColumnSet((columns + other.columns).distinct())

    /** These columns but the [other] ones. */
    infix fun except(other: ColumnSet<C>): ColumnSet<C> = other.columns.toSet().let { o -> ColumnSet(columns.filter { it !in o }) }
}

/**
 * Chooses columns of the [dataFrame] (after Kotlin DataFrame's column selection DSL):
 * `df.select { cols("name") and colsOf<Double>() }`, `df.remove { nameStartsWith("tmp") }`.
 *
 * @author Luc Girardin
 */
class ColumnsSelector<C>(val dataFrame: DataFrame<*, C, *>) {
    /** All the columns. */
    fun all(): ColumnSet<C> = ColumnSet(dataFrame.columns().toList())

    /** These columns; each must be one of the data frame. */
    fun cols(vararg columns: C): ColumnSet<C> = ColumnSet(columns.asList().onEach { dataFrame.requireColumn(it) })

    /** The columns whose key the [predicate] accepts. */
    fun cols(predicate: (C) -> Boolean): ColumnSet<C> = ColumnSet(dataFrame.columns().filter(predicate))

    /** The [column] of this key. */
    fun col(column: ColumnKey<C, *>): ColumnSet<C> = cols(column.key)

    /**
     * The columns whose values are of the class [type]: exactly it (no subclasses: Kotlin common code cannot tell them),
     * but [Number] chooses every numeric column and [Any] every column.
     */
    fun colsOf(type: KClass<*>): ColumnSet<C> = cols { column ->
        val c = dataFrame.getColumnClass(column)
        type == Any::class || c == type || (type == Number::class && c in NUMERIC)
    }

    /** The columns whose values are of the class [T]. */
    inline fun <reified T> colsOf(): ColumnSet<C> = colsOf(T::class)

    /** The columns of numbers. */
    fun numeric(): ColumnSet<C> = colsOf(Number::class)

    /** The columns whose name starts with the [prefix]. */
    fun nameStartsWith(prefix: String): ColumnSet<C> = cols { (dataFrame.getColumnName(it) ?: it.toString()).startsWith(prefix) }

    /** The columns whose name contains the [text]. */
    fun nameContains(text: String): ColumnSet<C> = cols { (dataFrame.getColumnName(it) ?: it.toString()).contains(text) }

    companion object {
        internal val NUMERIC: Set<KClass<*>> =
            setOf(Number::class, Double::class, Float::class, Long::class, Int::class, Short::class, Byte::class)
    }
}

private fun <C> DataFrame<*, C, *>.requireColumn(column: C) {
    require(columnIndex.contains(column)) { "No column $column (columns: ${columns().toList()})" }
}

/** The [columns] only, in their order (those the data frame later loses dropped). */
fun <R, C, V> DataFrame<R, C, V>.select(columns: Iterable<C>): DataFrame<R, C, V> {
    val chosen = columns.toList().distinct().onEach { requireColumn(it) }
    return ColumnsView(this) { chosen }
}

/** The data frame with these [columns] only, in this order: a view. */
fun <R, C, V> DataFrame<R, C, V>.select(vararg columns: C): DataFrame<R, C, V> = select(columns.asList())

/** The columns the [selector] chooses, chosen again whenever the columns of the data frame change. */
fun <R, C, V> DataFrame<R, C, V>.select(selector: ColumnsSelector<C>.() -> ColumnSet<C>): DataFrame<R, C, V> {
    ColumnsSelector(this).selector().columns.forEach { requireColumn(it) }
    return ColumnsView(this) { ColumnsSelector(it).selector().columns }
}

/** All the columns but the [columns] (those not in the data frame ignored), the columns added later included. */
fun <R, C, V> DataFrame<R, C, V>.remove(columns: Iterable<C>): DataFrame<R, C, V> {
    val removed = columns.toSet()
    return ColumnsView(this) { df -> df.columns().filter { it !in removed } }
}

/** The data frame without these [columns]: a view. */
fun <R, C, V> DataFrame<R, C, V>.remove(vararg columns: C): DataFrame<R, C, V> = remove(columns.asList())

/** All the columns but those the [selector] chooses, chosen again whenever the columns of the data frame change. */
fun <R, C, V> DataFrame<R, C, V>.remove(selector: ColumnsSelector<C>.() -> ColumnSet<C>): DataFrame<R, C, V> =
    ColumnsView(this) { df -> (ColumnsSelector(df).selector().let { ColumnsSelector(df).all() except it }).columns }

/**
 * The columns of the [source] that [choose] picks (again after any change of its structure), its rows the same: its
 * events passed on as they are (their kind and rows kept), those of the columns not picked only dropped.
 */
private class ColumnsView<R, C, V>(private val source: DataFrame<R, C, V>, choose: (DataFrame<R, C, V>) -> List<C>) :
    ReMappedDataFrame<R, C, V>(source, object : ReMappedRecipe<R, C> {
        override fun buildRowIndex(): UniqueIndex<R> = source.rowIndex
        override fun buildColumnIndex(): UniqueIndex<C> =
            DefaultUniqueIndex(choose(source).filter { source.columnIndex.contains(it) }.toMutableList())
    }), SlicedDataFrame<C> {
    override val isStill: Boolean get() = (source as? AbstractDataFrame<*, *, *>)?.isStill == true
    override val canChange: Boolean get() = source.canChange

    override fun columnSlice(column: C): ColumnSlice? = if (columnIndex.contains(column)) source.columnSlice(column) else null

    override fun originalDataFrameChanged(event: DataFrameEvent<R, C>) {
        if (event.isStructureChanged) invalidate()
        val affected = event.affectedColumns?.filter { columnIndex.contains(it) }
        if (affected != null && affected.isEmpty() && !event.isStructureChanged) return
        notifyDataFrameChanged(DataFrameEvent(event.affectedRows, affected, event.isStructureChanged, event.kind))
    }
}

/** The columns renamed: their key (and name) [renames] old to new; the others as they are. */
@Suppress("UNCHECKED_CAST") // the values are those of this data frame
fun <R, C, V> DataFrame<R, C, V>.rename(vararg renames: Pair<C, C>): DataFrame<R, C, V> =
    RenamedDataFrame(this, renames.toMap()) as DataFrame<R, C, V>

/**
 * A column added at the end, of the class [type], its values computed by [compute] from each row when read (as in
 * Kotlin DataFrame's `add`). Replaces the column of that key if the data frame has one.
 */
fun <R, C> DataFrame<R, C, *>.add(column: C, type: KClass<*>, compute: (DataRow<R, C>) -> Any?): DataFrame<R, C, Any?> =
    AddedColumnDataFrame(this, column, type, compute)

/**
 * The data frame with a [column] more, whose value is computed from the row: `df.add("total") { it.double("price") * 2
 * }`.
 */
inline fun <R, C, reified T> DataFrame<R, C, *>.add(column: C, noinline compute: (DataRow<R, C>) -> T): DataFrame<R, C, Any?> =
    add(column, T::class, compute)

/** The data frame with a [column] more, whose value is computed from the row. */
inline fun <R, C, reified T> DataFrame<R, C, *>.add(column: ColumnKey<C, T>, noinline compute: (DataRow<R, C>) -> T): DataFrame<R, C, Any?> =
    add(column.key, column.type, compute)

/** The columns renamed by [transform] (the key of each column now; the columns added later keep theirs). */
fun <R, C, V> DataFrame<R, C, V>.rename(transform: (C) -> C): DataFrame<R, C, V> =
    rename(*columns().map { it to transform(it) }.filter { it.first != it.second }.toTypedArray())

/**
 * The [columns] moved to the position [to] among the columns (in their order), the others in theirs; again whenever
 * the columns of the data frame change.
 */
fun <R, C, V> DataFrame<R, C, V>.move(vararg columns: C, to: Int): DataFrame<R, C, V> {
    columns.forEach { requireColumn(it) }
    val moved = columns.asList()
    return ColumnsView(this) { df ->
        val present = moved.filter { df.columnIndex.contains(it) }
        val others = df.columns().filter { it !in moved }.toMutableList()
        others.addAll(to.coerceIn(0, others.size), present)
        others
    }
}

/** The [columns] moved first. */
fun <R, C, V> DataFrame<R, C, V>.moveToStart(vararg columns: C): DataFrame<R, C, V> = move(*columns, to = 0)

/** The [columns] moved last. */
fun <R, C, V> DataFrame<R, C, V>.moveToEnd(vararg columns: C): DataFrame<R, C, V> = move(*columns, to = Int.MAX_VALUE)

/** The [columns] moved just after the column [after]. */
fun <R, C, V> DataFrame<R, C, V>.moveAfter(vararg columns: C, after: C): DataFrame<R, C, V> {
    columns.forEach { requireColumn(it) }
    requireColumn(after)
    val moved = columns.asList()
    return ColumnsView(this) { df ->
        val others = df.columns().filter { it !in moved }.toMutableList()
        val at = others.indexOf(after)
        others.addAll(if (at < 0) others.size else at + 1, moved.filter { df.columnIndex.contains(it) })
        others
    }
}

/** The columns ordered by [comparator] of their keys. */
fun <R, C, V> DataFrame<R, C, V>.reorderColumns(comparator: Comparator<C>): DataFrame<R, C, V> =
    ColumnsView(this) { df -> df.columns().sortedWith(comparator) }

/** The columns ordered by their names (alphabetically), or the reverse. */
fun <R, C, V> DataFrame<R, C, V>.sortColumnsByName(descending: Boolean = false): DataFrame<R, C, V> =
    ColumnsView(this) { df ->
        val sorted = df.columns().sortedBy { df.getColumnName(it) ?: it.toString() }
        if (descending) sorted.reversed() else sorted
    }

/** A column computed from each row (as [add]) put at the position [at] among the columns. */
fun <R, C> DataFrame<R, C, *>.insert(column: C, at: Int, type: KClass<*>, compute: (DataRow<R, C>) -> Any?): DataFrame<R, C, Any?> =
    add(column, type, compute).move(column, to = at)

/** The data frame with a [column] more at the position [at], whose value is computed from the row. */
inline fun <R, C, reified T> DataFrame<R, C, *>.insert(column: C, at: Int, noinline compute: (DataRow<R, C>) -> T): DataFrame<R, C, Any?> =
    insert(column, at, T::class, compute)

/** The [column] to replace by another, in its place: `df.replace("price").with("price_chf") { it.double("price") * 0.9 }`. */
fun <R, C> DataFrame<R, C, *>.replace(column: C): Replace<R, C> = Replace(this, column)

/**
 * A column to replace (see [replace]).
 *
 * @author Luc Girardin
 */
class Replace<R, C> internal constructor(private val dataFrame: DataFrame<R, C, *>, private val column: C) {
    init {
        dataFrame.requireColumn(column)
    }

    /**
     * The column replaced, in its place, by the column [key] of the class [type], its values computed from each row
     * when read (as [add]); a column of the key [key] elsewhere is removed.
     */
    fun with(key: C, type: KClass<*>, compute: (DataRow<R, C>) -> Any?): DataFrame<R, C, Any?> {
        val replaced = column
        return ColumnsView(dataFrame.add(key, type, compute)) {
            dataFrame.columns().mapNotNull { c -> if (c == replaced) key else if (c == key) null else c }
        }
    }

    /** The data frame with the column [key] in place of the one replaced, its value computed from the row. */
    inline fun <reified T> with(key: C, noinline compute: (DataRow<R, C>) -> T): DataFrame<R, C, Any?> = with(key, T::class, compute)
}

/** The columns that [block] declares, computed from each row, added at the end in their order (as [add]). */
fun <R, C> DataFrame<R, C, *>.add(block: AddColumns<R, C>.() -> Unit): DataFrame<R, C, Any?> {
    @Suppress("UNCHECKED_CAST")
    var result = this as DataFrame<R, C, Any?>
    for ((key, type, compute) in AddColumns<R, C>().apply(block).columns) result = result.add(key, type, compute)
    return result
}

/**
 * The columns added by [add].
 *
 * @author Luc Girardin
 */
class AddColumns<R, C> @PublishedApi internal constructor() {
    @PublishedApi
    internal val columns = ArrayList<Triple<C, KClass<*>, (DataRow<R, C>) -> Any?>>()

    /** A column [key] of the class [type], its value computed from each row. */
    fun column(key: C, type: KClass<*>, compute: (DataRow<R, C>) -> Any?) {
        columns.add(Triple(key, type, compute))
    }

    /** Adds the column [key], whose value is computed from the row. */
    inline fun <reified T> column(key: C, noinline compute: (DataRow<R, C>) -> T) = column(key, T::class, compute)
}

// ---------------------------------------------------------------------------------------------------------------------
// Rows

/** The rows of the data frame of [addresses] (computed again whenever the data frame changes), in their order. */
private class RowsView<R, C, V> private constructor(private val recipe: RowsRecipe<R, C, V>, private val other: DataFrame<*, *, *>?) :
    ReMappedDataFrame<R, C, V>(recipe.source, recipe), SlicedDataFrame<C>, Forgetful {
    /** The [addresses] are computed again after a change of the [source] or of the [other] data frame that they depend on. */
    constructor(source: DataFrame<R, C, V>, other: DataFrame<*, *, *>? = null, addresses: (DataFrame<R, C, V>) -> IntArray) : this(RowsRecipe(source, addresses), other)

    // held here: the other data frame only holds it weakly
    private val otherListener = object : DataFrameListener<Any?, Any?> {
        override fun dataFrameChanged(event: DataFrameEvent<Any?, Any?>) = originalDataFrameChanged()
    }

    init {
        @Suppress("UNCHECKED_CAST")
        if (other != null && other !== recipe.source) (other as DataFrame<Any?, Any?, Any?>).addWeakDataFrameListener(otherListener)
    }

    override val isStill: Boolean get() = listOfNotNull(recipe.source, other).all { (it as? AbstractDataFrame<*, *, *>)?.isStill == true }
    override val canChange: Boolean get() = listOfNotNull(recipe.source, other).any { it.canChange }

    override fun forget() = invalidate()

    // the rows kept may depend on the values: choose them again on any change
    override fun originalDataFrameChanged(event: DataFrameEvent<R, C>) {
        originalDataFrameChanged()
    }

    override fun columnSlice(column: C): ColumnSlice? {
        val inner = recipe.source.columnSlice(column) ?: return null
        // the rows chosen (again, if the source changed)
        rowIndex
        return inner.remap(recipe.addresses ?: return null)
    }

    /** The addresses of the rows chosen now (chosen again first if the source changed). */
    val addresses: IntArray?
        get() {
            rowIndex
            return recipe.addresses
        }
}

/**
 * The addresses in its source of the rows of a view made by [filterRows], as they are now (the very array its function
 * returned, until it is called again); null for other data frames.
 */
internal fun DataFrame<*, *, *>.chosenAddresses(): IntArray? = (this as? RowsView<*, *, *>)?.addresses

/** Chooses the rows of a [RowsView], keeping their [addresses] in the [source]. */
private class RowsRecipe<R, C, V>(val source: DataFrame<R, C, V>, private val choose: (DataFrame<R, C, V>) -> IntArray) : ReMappedRecipe<R, C> {
    var addresses: IntArray? = null
        private set

    override fun buildRowIndex(): UniqueIndex<R> = choose(source).let { addresses = it; source.rowIndex.keepAddresses(it) }
    override fun buildColumnIndex(): UniqueIndex<C> = source.columnIndex
}

private fun <R, C, V> DataFrame<R, C, V>.rowsView(addresses: (DataFrame<R, C, V>) -> IntArray): DataFrame<R, C, V> =
    RowsView(this, null, addresses)

/**
 * The rows of the data frame at the [addresses] it computes (chosen again whenever the data frame changes), in their
 * order: a view whose columns are read from those of the data frame (as slices where it gives them).
 */
fun <R, C, V> DataFrame<R, C, V>.filterRows(addresses: (DataFrame<R, C, V>) -> IntArray): DataFrame<R, C, V> = RowsView(this, null, addresses)

/** The rows for which [predicate] is true. */
fun <R, C, V> DataFrame<R, C, V>.filter(predicate: (DataRow<R, C>) -> Boolean): DataFrame<R, C, V> = rowsView { df ->
    val kept = IntArrayList()
    val reader = RowReader(df)
    for (i in 0 until df.rowCount) if (predicate(DataRow(df, DataRow.NO_KEY, i, reader))) kept.add(i)
    kept.toIntArray()
}

/**
 * The rows whose number in the [column] [predicate] accepts (nulls and other values never): the column read at once,
 * without boxing for the columns held unboxed.
 */
fun <R, C, V> DataFrame<R, C, V>.filterDouble(column: C, predicate: (Double) -> Boolean): DataFrame<R, C, V> {
    requireColumn(column)
    return rowsView { df ->
        val slice = df.columnSlice(column)
        val c = slice?.column
        if (c is DoubleColumn && c.nulls == null) return@rowsView keptDoubles(c.values, slice.addresses, df.rowCount, predicate)
        val kept = IntArrayList()
        if (slice == null || !slice.forEachDouble { i, v -> if (predicate(v)) kept.add(i) }) {
            val values = df.readValues(column)
            for (i in values.indices) (values[i] as? Number)?.let { if (predicate(it.toDouble())) kept.add(i) }
        }
        kept.toIntArray()
    }
}

/**
 * The rows of 0 until [n] whose value (values[addresses[i]], or values[i] without [addresses]) [predicate] accepts: each
 * row written where the next kept one goes and kept by moving on, rather than by a branch, which a predicate true of
 * rows at random has mispredicted half the time. On one thread: the [predicate] is the caller's.
 */
private fun keptDoubles(values: DoubleArray, addresses: IntArray?, n: Int, predicate: (Double) -> Boolean): IntArray {
    val kept = IntArray(n)
    var k = 0
    if (addresses == null) {
        for (i in 0 until n) { kept[k] = i; k += if (predicate(values[i])) 1 else 0 }
    } else {
        for (i in 0 until n) { val a = addresses[i]; kept[k] = i; k += if (a >= 0 && predicate(values[a])) 1 else 0 }
    }
    return if (k == n) kept else kept.copyOf(k)
}

/** The rows whose value in the [column] [predicate] accepts, the column read at once. */
fun <R, C, V> DataFrame<R, C, V>.filterBy(column: C, predicate: (Any?) -> Boolean): DataFrame<R, C, V> {
    requireColumn(column)
    return rowsView { df ->
        val kept = IntArrayList()
        val values = df.readValues(column)
        for (i in values.indices) if (predicate(values[i])) kept.add(i)
        kept.toIntArray()
    }
}

/** The first [n] rows. */
fun <R, C, V> DataFrame<R, C, V>.take(n: Int): DataFrame<R, C, V> = rowsView { df -> IntArray(minOf(n, df.rowCount)) { it } }

/** The last [n] rows. */
fun <R, C, V> DataFrame<R, C, V>.takeLast(n: Int): DataFrame<R, C, V> = rowsView { df ->
    val count = minOf(n, df.rowCount)
    IntArray(count) { df.rowCount - count + it }
}

/** All the rows but the first [n]. */
fun <R, C, V> DataFrame<R, C, V>.drop(n: Int): DataFrame<R, C, V> = rowsView { df ->
    IntArray(maxOf(0, df.rowCount - n)) { n + it }
}

/** All the rows but the last [n]. */
fun <R, C, V> DataFrame<R, C, V>.dropLast(n: Int): DataFrame<R, C, V> = rowsView { df -> IntArray(maxOf(0, df.rowCount - n)) { it } }

/** The rows in a random order, the same for the same [seed] (shuffled again whenever the data frame changes). */
fun <R, C, V> DataFrame<R, C, V>.shuffle(seed: Long? = null): DataFrame<R, C, V> = rowsView { df ->
    val random = if (seed == null) kotlin.random.Random.Default else kotlin.random.Random(seed)
    ownRows(df.rowCount).also { it.shuffle(random) }
}

/** [n] rows drawn at random, each at most once, in the order drawn, the same for the same [seed]. */
fun <R, C, V> DataFrame<R, C, V>.sample(n: Int, seed: Long? = null): DataFrame<R, C, V> = rowsView { df ->
    val random = if (seed == null) kotlin.random.Random.Default else kotlin.random.Random(seed)
    val all = ownRows(df.rowCount)
    val k = minOf(n, all.size)
    // a partial Fisher-Yates shuffle
    for (i in 0 until k) {
        val j = i + random.nextInt(all.size - i)
        val t = all[i]; all[i] = all[j]; all[j] = t
    }
    all.copyOf(k)
}

/** The rows in consecutive data frames of [size] rows (the last one smaller), as they are now. */
fun <R, C, V> DataFrame<R, C, V>.chunked(size: Int): List<DataFrame<R, C, V>> {
    require(size > 0) { "A chunk has at least one row: $size" }
    return (0 until rowCount step size).map { from -> rowsView { df -> IntArray(maxOf(0, minOf(size, df.rowCount - from))) { from + it } } }
}

/** The first [n] rows (5 by default). */
fun <R, C, V> DataFrame<R, C, V>.head(n: Int = 5): DataFrame<R, C, V> = take(n)

/** The rows ordered by [comparator] (a stable sort: rows that compare equal stay in their order). */
fun <R, C, V> DataFrame<R, C, V>.sortWith(comparator: Comparator<DataRow<R, C>>): DataFrame<R, C, V> = rowsView { df ->
    val rows = df.rows().map { DataRow(df, it) }
    rows.indices.sortedWith { a, b -> comparator.compare(rows[a], rows[b]) }.toIntArray()
}

/**
 * The rows ordered by the values of the [columns], the first one first (numbers by value, strings alphabetically, see
 * [UniversalComparator]), nulls last.
 */
fun <R, C, V> DataFrame<R, C, V>.sortBy(vararg columns: C): DataFrame<R, C, V> = sortByColumns(columns.asList(), false)

/** The rows ordered by the values of the [columns], largest first, nulls last. */
fun <R, C, V> DataFrame<R, C, V>.sortByDescending(vararg columns: C): DataFrame<R, C, V> = sortByColumns(columns.asList(), true)

/**
 * The rows ordered by the values of the [columns], read once per column (unboxed or ranked where they can) rather than
 * compared cell by cell (numbers by value, strings alphabetically, see [UniversalComparator]), stably, nulls last.
 */
private fun <R, C, V> DataFrame<R, C, V>.sortByColumns(columns: List<C>, descending: Boolean): DataFrame<R, C, V> {
    columns.forEach { requireColumn(it) }
    return rowsView { df -> df.sortedAddresses(columns, List(columns.size) { descending }, List(columns.size) { false }) }
}

/**
 * The rows ordered as [order] says, column by column, each ascending or descending, its nulls first or last:
 * `df.sortBy { "category".asc() and "price".desc().nullsFirst() }` (as Kotlin DataFrame's sortBy with desc() and
 * nullsLast()). Read once per column, as [sortBy] of columns; stable.
 */
fun <R, C, V> DataFrame<R, C, V>.sortBy(order: SortColumns<C>.() -> RowOrder<C>): DataFrame<R, C, V> {
    val keys = SortColumns<C>().order()
    keys.columns.forEach { requireColumn(it) }
    return rowsView { df -> df.sortedAddresses(keys.columns, keys.descending, keys.nullsFirst) }
}

/**
 * The addresses of the rows in the order [order] says, as [sortBy] orders them (read once per column, unboxed or ranked
 * where they can, stably), for a caller that keeps its own view of the rows (the order of a table).
 */
fun <C> DataFrame<*, C, *>.addressesSortedBy(order: SortColumns<C>.() -> RowOrder<C>): IntArray {
    val keys = SortColumns<C>().order()
    keys.columns.forEach { requireColumn(it) }
    return sortedAddresses(keys.columns, keys.descending, keys.nullsFirst)
}

/**
 * An order of the rows by some columns (see [sortBy]), made by [SortColumns].
 *
 * @author Luc Girardin
 */
class RowOrder<C> internal constructor(
    internal val columns: List<C>,
    internal val descending: List<Boolean>,
    internal val nullsFirst: List<Boolean>,
) {
    /** By these columns, then by the [other] ones among the rows these find equal. */
    infix fun and(other: RowOrder<C>): RowOrder<C> =
        RowOrder(columns + other.columns, descending + other.descending, nullsFirst + other.nullsFirst)

    /** The nulls of the last column first. */
    fun nullsFirst(): RowOrder<C> = RowOrder(columns, descending, nullsFirst.dropLast(1) + true)

    /** The nulls of the last column last (as by default). */
    fun nullsLast(): RowOrder<C> = RowOrder(columns, descending, nullsFirst.dropLast(1) + false)
}

/**
 * The columns to sort by, in [sortBy]: `"a".asc()`, `"b".desc()`, `"c".nullsFirst()`, joined by `and`.
 *
 * @author Luc Girardin
 */
class SortColumns<C> internal constructor() {
    /** By this column, smallest first, nulls last. */
    fun C.asc(): RowOrder<C> = RowOrder(listOf(this), listOf(false), listOf(false))

    /** By this column, largest first, nulls last. */
    fun C.desc(): RowOrder<C> = RowOrder(listOf(this), listOf(true), listOf(false))

    /** By this column, smallest first, nulls first. */
    fun C.nullsFirst(): RowOrder<C> = asc().nullsFirst()

    /** By this column, smallest first, nulls last. */
    fun C.nullsLast(): RowOrder<C> = asc()

    /** Sorts by this column in ascending order. */
    fun ColumnKey<C, *>.asc(): RowOrder<C> = key.asc()

    /** Sorts by this column in descending order. */
    fun ColumnKey<C, *>.desc(): RowOrder<C> = key.desc()
}

/** The first row of each distinct combination of values of the [columns] (all of them if none). */
fun <R, C, V> DataFrame<R, C, V>.distinct(vararg columns: C): DataFrame<R, C, V> {
    columns.forEach { requireColumn(it) }
    return rowsView { df -> df.groups(if (columns.isEmpty()) df.columns().toList() else columns.asList()).firsts }
}

/**
 * The first row of each distinct combination of values of the [columns], all the columns kept: the same as [distinct]
 * of columns, by the name of Kotlin DataFrame (whose distinct of columns keeps those columns only).
 */
fun <R, C, V> DataFrame<R, C, V>.distinctBy(vararg columns: C): DataFrame<R, C, V> {
    require(columns.isNotEmpty()) { "No column to tell the rows apart" }
    return distinct(*columns)
}

/** The rows in the reverse order. */
fun <R, C, V> DataFrame<R, C, V>.reverse(): DataFrame<R, C, V> = rowsView { df -> IntArray(df.rowCount) { df.rowCount - 1 - it } }

/** The last [n] rows (5 by default). */
fun <R, C, V> DataFrame<R, C, V>.tail(n: Int = 5): DataFrame<R, C, V> = takeLast(n)

/** The first rows, as long as [predicate] is true. */
fun <R, C, V> DataFrame<R, C, V>.takeWhile(predicate: (DataRow<R, C>) -> Boolean): DataFrame<R, C, V> = rowsView { df ->
    IntArray(df.leadingRows(predicate)) { it }
}

/** The rows after the first ones for which [predicate] is true. */
fun <R, C, V> DataFrame<R, C, V>.dropWhile(predicate: (DataRow<R, C>) -> Boolean): DataFrame<R, C, V> = rowsView { df ->
    val n = df.leadingRows(predicate)
    IntArray(df.rowCount - n) { n + it }
}

private fun <R, C> DataFrame<R, C, *>.leadingRows(predicate: (DataRow<R, C>) -> Boolean): Int {
    var n = 0
    for (row in rows()) {
        if (!predicate(DataRow(this, row))) break
        n++
    }
    return n
}

/**
 * The rows whose [values] are those of their columns (a cross-section, as Kotlin DataFrame's xs), without those
 * columns: `sales.xs("year" to 2024, "region" to "EU")`.
 */
fun <R, C, V> DataFrame<R, C, V>.xs(vararg values: Pair<C, Any?>): DataFrame<R, C, V> {
    require(values.isNotEmpty()) { "No value to choose the rows by" }
    values.forEach { requireColumn(it.first) }
    return rowsView { df ->
        val columns = values.map { df.readValues(it.first) }
        val kept = IntArrayList()
        for (i in 0 until df.rowCount) if (values.indices.all { k -> columns[k][i] == values[k].second }) kept.add(i)
        kept.toIntArray()
    }.remove(values.map { it.first })
}

/** Each row [n] times one after the other, numbered from 0. */
fun <C> DataFrame<*, C, *>.duplicateRows(n: Int): DataFrame<Int, C, Any?> {
    require(n >= 0) { "A row cannot be repeated $n times" }
    return RenumberedRows(this) { df -> IntArray(df.rowCount * n) { it / n } }
}

/**
 * The rows of the data frame then those of the [values], row after row (a value for each of its columns, in their
 * order, as they are now), numbered from 0: as Kotlin DataFrame's append.
 */
fun <C> DataFrame<*, C, *>.append(vararg values: Any?): DataFrame<Int, C, Any?> {
    val columns = columns().toList()
    require(columns.isNotEmpty() && values.size % columns.size == 0) { "${values.size} values for ${columns.size} columns" }
    val rows = values.size / columns.size
    val added = ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, rows - 1), columns.mapIndexed { c, key ->
        val column = List(rows) { values[it * columns.size + c] }
        val type = getColumnClass(key)
        key to dataColumnOf(if (column.all { it == null || type == Any::class || isOfType(it, type, typeCode(type)) }) type else commonClass(column), column)
    })
    return concat(added)
}

/** A column [column] first, numbering the rows from 0 (as Kotlin DataFrame's addId). */
fun <R, C> DataFrame<R, C, *>.addId(column: C): DataFrame<R, C, Any?> =
    withComputedColumn(column, Int::class) { df -> IntColumn(ownRows(df.rowCount)) }.move(column, to = 0)

/** A column "id" first, numbering the rows from 0. */
fun <R> DataFrame<R, String, *>.addId(): DataFrame<R, String, Any?> = addId("id")

/** The rows of the [source] at the addresses [choose] gives (the same one may come again), numbered from 0. */
private class RenumberedRows<C>(private val source: DataFrame<*, C, *>, private val choose: (DataFrame<*, C, *>) -> IntArray) :
    DerivedDataFrame<Int, C, IntArray>(listOf(source)), SlicedDataFrame<C> {
    override fun computeLayout(): IntArray = choose(source)

    override val rowIndex: UniqueIndex<Int> get() = IntegerRangeUniqueIndex(0, layout.size - 1)
    override val columnIndex: UniqueIndex<C> get() = source.columnIndex
    override fun getRowClass(row: Int): KClass<*>? = null
    override fun getColumnClass(column: C): KClass<*> = source.getColumnClass(column)
    override fun getColumnName(column: C): String? = source.getColumnName(column)

    @Suppress("UNCHECKED_CAST")
    override fun getValueAt(row: Int, column: C): Any? =
        (source as DataFrame<Any?, C, *>).getValueAt(source.getRowKey(layout[row]), column)

    override fun columnSlice(column: C): ColumnSlice? = source.columnSlice(column)?.remap(layout)
}

// ---------------------------------------------------------------------------------------------------------------------
// Rows one by one

/** The first row; fails if there is none. */
fun <R, C> DataFrame<R, C, *>.first(): DataRow<R, C> = firstOrNull() ?: throw NoSuchElementException("The data frame has no row")

/** The first row, null if there is none. */
fun <R, C> DataFrame<R, C, *>.firstOrNull(): DataRow<R, C>? = if (rowCount == 0) null else DataRow(this, getRowKey(0))

/** The first row for which [predicate] is true; fails if there is none. */
fun <R, C> DataFrame<R, C, *>.first(predicate: (DataRow<R, C>) -> Boolean): DataRow<R, C> =
    firstOrNull(predicate) ?: throw NoSuchElementException("No row matches")

/** The first row for which [predicate] is true, null if there is none. */
fun <R, C> DataFrame<R, C, *>.firstOrNull(predicate: (DataRow<R, C>) -> Boolean): DataRow<R, C>? {
    for (row in rows()) DataRow(this, row).let { if (predicate(it)) return it }
    return null
}

/** The last row; fails if there is none. */
fun <R, C> DataFrame<R, C, *>.last(): DataRow<R, C> = lastOrNull() ?: throw NoSuchElementException("The data frame has no row")

/** The last row, null if there is none. */
fun <R, C> DataFrame<R, C, *>.lastOrNull(): DataRow<R, C>? = if (rowCount == 0) null else DataRow(this, getRowKey(rowCount - 1))

/** The last row for which [predicate] is true; fails if there is none. */
fun <R, C> DataFrame<R, C, *>.last(predicate: (DataRow<R, C>) -> Boolean): DataRow<R, C> =
    lastOrNull(predicate) ?: throw NoSuchElementException("No row matches")

/** The last row for which [predicate] is true, null if there is none. */
fun <R, C> DataFrame<R, C, *>.lastOrNull(predicate: (DataRow<R, C>) -> Boolean): DataRow<R, C>? {
    for (i in rowCount - 1 downTo 0) DataRow(this, getRowKey(i)).let { if (predicate(it)) return it }
    return null
}

/** The only row; fails if there is none or more than one. */
fun <R, C> DataFrame<R, C, *>.single(): DataRow<R, C> {
    require(rowCount == 1) { "The data frame has $rowCount rows, not one" }
    return DataRow(this, getRowKey(0))
}

/** The only row, null if there is none or more than one. */
fun <R, C> DataFrame<R, C, *>.singleOrNull(): DataRow<R, C>? = if (rowCount == 1) DataRow(this, getRowKey(0)) else null

/** The only row for which [predicate] is true; fails if there is none or more than one. */
fun <R, C> DataFrame<R, C, *>.single(predicate: (DataRow<R, C>) -> Boolean): DataRow<R, C> {
    var found: DataRow<R, C>? = null
    for (row in rows()) {
        val r = DataRow(this, row)
        if (!predicate(r)) continue
        require(found == null) { "More than one row matches" }
        found = r
    }
    return found ?: throw NoSuchElementException("No row matches")
}

/** The only row for which [predicate] is true, null if there is none or more than one. */
fun <R, C> DataFrame<R, C, *>.singleOrNull(predicate: (DataRow<R, C>) -> Boolean): DataRow<R, C>? {
    var found: DataRow<R, C>? = null
    for (row in rows()) {
        val r = DataRow(this, row)
        if (!predicate(r)) continue
        if (found != null) return null
        found = r
    }
    return found
}

/** Whether [predicate] is true for a row at least. */
fun <R, C> DataFrame<R, C, *>.any(predicate: (DataRow<R, C>) -> Boolean): Boolean = firstOrNull(predicate) != null

/** Whether [predicate] is true for every row (true if there is none). */
fun <R, C> DataFrame<R, C, *>.all(predicate: (DataRow<R, C>) -> Boolean): Boolean = firstOrNull { !predicate(it) } == null

/** Whether [predicate] is false for every row. */
fun <R, C> DataFrame<R, C, *>.none(predicate: (DataRow<R, C>) -> Boolean): Boolean = !any(predicate)

/** The number of rows for which [predicate] is true. */
fun <R, C> DataFrame<R, C, *>.count(predicate: (DataRow<R, C>) -> Boolean): Int {
    var n = 0
    for (row in rows()) if (predicate(DataRow(this, row))) n++
    return n
}

/** Whether the data frame has no row or no column. */
fun DataFrame<*, *, *>.isEmpty(): Boolean = rowCount == 0 || columnCount == 0

/** Whether the data frame has rows and columns. */
fun DataFrame<*, *, *>.isNotEmpty(): Boolean = !isEmpty()

/** What [transform] makes of each row, in order. */
inline fun <R, C, T> DataFrame<R, C, *>.map(transform: (DataRow<R, C>) -> T): List<T> {
    val result = ArrayList<T>(rowCount)
    for (row in rows()) result.add(transform(DataRow(this, row)))
    return result
}

/** The rows by the key [keySelector] gives them (the last row of a key kept). */
inline fun <R, C, K> DataFrame<R, C, *>.associateBy(keySelector: (DataRow<R, C>) -> K): Map<K, DataRow<R, C>> {
    val result = LinkedHashMap<K, DataRow<R, C>>()
    for (row in rows()) DataRow(this, row).let { result[keySelector(it)] = it }
    return result
}

/** The keys and values [transform] makes of the rows (the last value of a key kept). */
inline fun <R, C, K, T> DataFrame<R, C, *>.associate(transform: (DataRow<R, C>) -> Pair<K, T>): Map<K, T> {
    val result = LinkedHashMap<K, T>()
    for (row in rows()) transform(DataRow(this, row)).let { result[it.first] = it.second }
    return result
}

/** The row with the smallest value of the [column] (the first of equal ones; nulls and NaN ignored), null if none. */
fun <R, C> DataFrame<R, C, *>.minByOrNull(column: C): DataRow<R, C>? = extremeRow(column, false)

/** The row with the largest value of the [column] (the first of equal ones; nulls and NaN ignored), null if none. */
fun <R, C> DataFrame<R, C, *>.maxByOrNull(column: C): DataRow<R, C>? = extremeRow(column, true)

/** The row with the smallest value of the [column]; fails if none has one. */
fun <R, C> DataFrame<R, C, *>.minBy(column: C): DataRow<R, C> = minByOrNull(column) ?: throw NoSuchElementException("No value in $column")

/** The row with the largest value of the [column]; fails if none has one. */
fun <R, C> DataFrame<R, C, *>.maxBy(column: C): DataRow<R, C> = maxByOrNull(column) ?: throw NoSuchElementException("No value in $column")

/** The row for which [selector] gives the smallest value (the first of equal ones; nulls ignored), null if none. */
inline fun <R, C, T : Comparable<T>> DataFrame<R, C, *>.minByOrNull(selector: (DataRow<R, C>) -> T?): DataRow<R, C>? {
    var best: DataRow<R, C>? = null
    var smallest: T? = null
    for (row in rows()) {
        val r = DataRow(this, row)
        val v = selector(r) ?: continue
        if (smallest == null || v < smallest) { smallest = v; best = r }
    }
    return best
}

/** The row for which [selector] gives the largest value (the first of equal ones; nulls ignored), null if none. */
inline fun <R, C, T : Comparable<T>> DataFrame<R, C, *>.maxByOrNull(selector: (DataRow<R, C>) -> T?): DataRow<R, C>? {
    var best: DataRow<R, C>? = null
    var largest: T? = null
    for (row in rows()) {
        val r = DataRow(this, row)
        val v = selector(r) ?: continue
        if (largest == null || v > largest) { largest = v; best = r }
    }
    return best
}

private fun <R, C> DataFrame<R, C, *>.extremeRow(column: C, largest: Boolean): DataRow<R, C>? {
    requireColumn(column)
    val address = extremeAddresses(column, largest, null, 1)[0]
    return if (address < 0) null else DataRow(this, getRowKey(address))
}

/**
 * For each of the [k] groups of the rows ([codes]: the group of each row; all in one if null), the address of the row
 * with the smallest (largest if [largest]) value of the [column], the first of equal ones, nulls and NaN ignored; -1
 * if none. Numbers compared unboxed.
 */
internal fun <C> DataFrame<*, C, *>.extremeAddresses(column: C, largest: Boolean, codes: IntArray?, k: Int): IntArray {
    val best = noRows(k)
    if (getColumnClass(column) in ColumnSlice.NUMERIC) {
        val (values, nulls) = doublesOf(column)
        val b = DoubleArray(k)
        for (i in values.indices) {
            if (nulls != null && nulls[i]) continue
            val v = values[i]
            if (v.isNaN()) continue
            val g = if (codes == null) 0 else codes[i]
            if (best[g] < 0 || (if (largest) v > b[g] else v < b[g])) {
                best[g] = i
                b[g] = v
            }
        }
    } else {
        val values = readValues(column)
        val comparator = UniversalComparator()
        for (i in values.indices) {
            val v = values[i] ?: continue
            if (v is Number && v.toDouble().isNaN()) continue
            val g = if (codes == null) 0 else codes[i]
            if (best[g] < 0 || comparator.compare(v, values[best[g]]).let { if (largest) it > 0 else it < 0 }) best[g] = i
        }
    }
    return best
}

// ---------------------------------------------------------------------------------------------------------------------
// Several data frames

/**
 * The rows of this data frame then those of [others], numbered from 0: the columns of all of them, in the order they
 * are first met; a column missing from a data frame is null in its rows. A column has the class it has in all the data
 * frames that have it, else Any.
 */
fun <C> DataFrame<*, C, *>.concat(vararg others: DataFrame<*, C, *>): DataFrame<Int, C, Any?> = ConcatDataFrame(listOf(this) + others)

/** The data frames one after the other, as [concat]. */
fun <C> Iterable<DataFrame<*, C, *>>.concat(): DataFrame<Int, C, Any?> = ConcatDataFrame(toList())

/**
 * Each row of this data frame with the row of the [other] whose key in [rightOn] is nearest its key in [on] (numbers,
 * or times of the same class: LocalDate, LocalDateTime, Instant, DateTimeTz), as pandas' `merge_asof`: by default the
 * last row of the [other] at or before it, [AsofDirection.FORWARD] the first at or after, [AsofDirection.NEAREST] the
 * closest; not one with the same key unless [allowExactMatches]; only within [tolerance] (a Number for numbers, a
 * [kotlin.time.Duration] for times) if given; only among the rows with the same values of the columns [by] (of
 * [rightBy] in the [other]). The rows stay in their order, neither data frame needs to be sorted, and of rows of the
 * [other] with the same key the last is taken backward, the first forward. The columns of the [other] it matches on
 * are left out; the others are null where no row matches. A view: it matches again after any change of either.
 */
fun <C> DataFrame<*, C, *>.mergeAsof(
    other: DataFrame<*, C, *>,
    on: C,
    vararg by: C,
    direction: AsofDirection = AsofDirection.BACKWARD,
    tolerance: Any? = null,
    allowExactMatches: Boolean = true,
    rightOn: C = on,
    rightBy: List<C> = by.asList(),
    onCollision: (C) -> C = ::collision,
): DataFrame<Int, C, Any?> =
    JoinDataFrame(
        this, other, by.asList() + on, rightBy + rightOn, JoinType.LEFT, onCollision,
        asof = AsofMatch(on, rightOn, by.asList(), rightBy, direction, tolerance, allowExactMatches),
    )

/** The join view of [sjoin]: [left] and [right] paired by how their geometries in [leftOn] and [rightOn] relate. */
internal fun <C> joinOnGeometries(
    left: DataFrame<*, C, *>,
    right: DataFrame<*, C, *>,
    leftOn: C,
    rightOn: C,
    how: JoinType,
    onCollision: (C) -> C,
    match: GeometryMatch<C>,
    distanceInto: C?,
): DataFrame<Int, C, Any?> = JoinDataFrame(left, right, listOf(leftOn), listOf(rightOn), how, onCollision, spatial = match, distanceInto = distanceInto)

/**
 * How the rows of two data frames are joined (see [join]): which rows without a match are kept, none, those of the
 * left, those of the right, or those of both.
 *
 * @author Luc Girardin
 */
enum class JoinType {
    /** The rows of both with the same keys. */
    INNER,

    /** Every row of the left one; the columns of the right null where no row matches. */
    LEFT,

    /** Every row of the right one; the columns of the left null where no row matches (its keys those of the right). */
    RIGHT,

    /** Every row of both. */
    FULL,
}

/**
 * The rows of both data frames with the same values in the columns [on] (the same keys in both; numbers of different
 * classes match if exactly of the same value, as 1, 1L and 1.0), numbered from 0: the columns of this data frame then
 * those of [other] but [on]. A column of [other] whose key is also in this data frame is given the key [onCollision]
 * returns (by default it fails).
 */
fun <C> DataFrame<*, C, *>.innerJoin(other: DataFrame<*, C, *>, vararg on: C, onCollision: (C) -> C = ::collision): DataFrame<Int, C, Any?> =
    JoinDataFrame(this, other, on.asList(), on.asList(), JoinType.INNER, onCollision)

/** As [innerJoin], but every row of this data frame is kept: the columns of [other] are null where no row matches. */
fun <C> DataFrame<*, C, *>.leftJoin(other: DataFrame<*, C, *>, vararg on: C, onCollision: (C) -> C = ::collision): DataFrame<Int, C, Any?> =
    JoinDataFrame(this, other, on.asList(), on.asList(), JoinType.LEFT, onCollision)

/**
 * As [innerJoin], but every row of [other] is kept: those no row of this data frame matches come after the others,
 * the columns of this data frame null there but the keys, which are those of [other].
 */
fun <C> DataFrame<*, C, *>.rightJoin(other: DataFrame<*, C, *>, vararg on: C, onCollision: (C) -> C = ::collision): DataFrame<Int, C, Any?> =
    JoinDataFrame(this, other, on.asList(), on.asList(), JoinType.RIGHT, onCollision)

/** As [leftJoin], then the rows of [other] no row of this data frame matches (as in [rightJoin]). */
fun <C> DataFrame<*, C, *>.fullJoin(other: DataFrame<*, C, *>, vararg on: C, onCollision: (C) -> C = ::collision): DataFrame<Int, C, Any?> =
    JoinDataFrame(this, other, on.asList(), on.asList(), JoinType.FULL, onCollision)

/**
 * [innerJoin] as pandas' `merge`: a column in both data frames (but [on]) is kept from each, the [suffixes] added to
 * its name, the first to that of this data frame and the second to that of [other] (`"_x" to "_y"`, pandas' own).
 */
fun DataFrame<*, String, *>.innerJoin(other: DataFrame<*, String, *>, vararg on: String, suffixes: Pair<String, String>): DataFrame<Int, String, Any?> =
    suffixedJoin(this, other, on.asList(), JoinType.INNER, suffixes)

/** [leftJoin] as pandas' `merge(how="left")`: a column in both is kept from each, with the [suffixes] (see [innerJoin]). */
fun DataFrame<*, String, *>.leftJoin(other: DataFrame<*, String, *>, vararg on: String, suffixes: Pair<String, String>): DataFrame<Int, String, Any?> =
    suffixedJoin(this, other, on.asList(), JoinType.LEFT, suffixes)

/** [rightJoin] as pandas' `merge(how="right")`: a column in both is kept from each, with the [suffixes] (see [innerJoin]). */
fun DataFrame<*, String, *>.rightJoin(other: DataFrame<*, String, *>, vararg on: String, suffixes: Pair<String, String>): DataFrame<Int, String, Any?> =
    suffixedJoin(this, other, on.asList(), JoinType.RIGHT, suffixes)

/** [fullJoin] as pandas' `merge(how="outer")`: a column in both is kept from each, with the [suffixes] (see [innerJoin]). */
fun DataFrame<*, String, *>.fullJoin(other: DataFrame<*, String, *>, vararg on: String, suffixes: Pair<String, String>): DataFrame<Int, String, Any?> =
    suffixedJoin(this, other, on.asList(), JoinType.FULL, suffixes)

private fun suffixedJoin(left: DataFrame<*, String, *>, right: DataFrame<*, String, *>, on: List<String>, type: JoinType, suffixes: Pair<String, String>): DataFrame<Int, String, Any?> {
    require(suffixes.first != suffixes.second) { "The suffixes ${suffixes.first} and ${suffixes.second} would give a column the same name twice" }
    return JoinDataFrame(left, right, on, on, type, { it + suffixes.second }, onLeftCollision = { it + suffixes.first })
}

/**
 * The columns joined on, a column of the left data frame with one of the right: `"id" match "customer"`.
 *
 * @author Luc Girardin
 */
class JoinColumns<C> internal constructor() {
    internal val pairs = ArrayList<Pair<C, C>>()

    /** The values of this column of the left data frame matched with those of the [right] column of the right one. */
    infix fun C.match(right: C) {
        pairs.add(this to right)
    }
}

/**
 * The rows of this data frame and [other] joined on columns that may have other keys in each:
 * `orders.join(customers, JoinType.LEFT) { "customer" match "id" }`. The key columns of [other] are left out.
 */
fun <C> DataFrame<*, C, *>.join(
    other: DataFrame<*, C, *>,
    type: JoinType = JoinType.INNER,
    onCollision: (C) -> C = ::collision,
    columns: JoinColumns<C>.() -> Unit,
): DataFrame<Int, C, Any?> {
    val pairs = JoinColumns<C>().apply(columns).pairs
    return JoinDataFrame(this, other, pairs.map { it.first }, pairs.map { it.second }, type, onCollision)
}

/** The rows of this data frame that a row of [other] matches on the columns [on] (a semi join), in their order. */
fun <R, C, V> DataFrame<R, C, V>.filterJoin(other: DataFrame<*, C, *>, vararg on: C): DataFrame<R, C, V> =
    matchingRows(other, on.asList(), true)

/** The rows of this data frame that no row of [other] matches on the columns [on] (an anti join), in their order. */
fun <R, C, V> DataFrame<R, C, V>.excludeJoin(other: DataFrame<*, C, *>, vararg on: C): DataFrame<R, C, V> =
    matchingRows(other, on.asList(), false)

/**
 * The rows of this data frame and [other] for which [condition] is true, as Kotlin DataFrame's joinWith:
 * `events.joinWith(periods) { e, p -> e.double("time") >= p.double("start") && e.double("time") < p.double("end") }`.
 * Every pair of rows is tried (a nested loop: for a match on equal values, [join] is much faster). The columns of this
 * data frame then all those of [other], a key of [other] also in this data frame given the key [onCollision] returns
 * (by default it fails). The [type] says which rows are kept without a match, as in [join].
 */
fun <C> DataFrame<*, C, *>.joinWith(
    other: DataFrame<*, C, *>,
    type: JoinType = JoinType.INNER,
    onCollision: (C) -> C = ::collision,
    condition: (left: DataRow<*, C>, right: DataRow<*, C>) -> Boolean,
): DataFrame<Int, C, Any?> = JoinDataFrame(this, other, emptyList(), emptyList(), type, onCollision, condition)

/** [joinWith] of the type [JoinType.INNER]. */
fun <C> DataFrame<*, C, *>.innerJoinWith(
    other: DataFrame<*, C, *>,
    onCollision: (C) -> C = ::collision,
    condition: (left: DataRow<*, C>, right: DataRow<*, C>) -> Boolean,
): DataFrame<Int, C, Any?> = joinWith(other, JoinType.INNER, onCollision, condition)

/** [joinWith] of the type [JoinType.LEFT]. */
fun <C> DataFrame<*, C, *>.leftJoinWith(
    other: DataFrame<*, C, *>,
    onCollision: (C) -> C = ::collision,
    condition: (left: DataRow<*, C>, right: DataRow<*, C>) -> Boolean,
): DataFrame<Int, C, Any?> = joinWith(other, JoinType.LEFT, onCollision, condition)

/** [joinWith] of the type [JoinType.RIGHT]. */
fun <C> DataFrame<*, C, *>.rightJoinWith(
    other: DataFrame<*, C, *>,
    onCollision: (C) -> C = ::collision,
    condition: (left: DataRow<*, C>, right: DataRow<*, C>) -> Boolean,
): DataFrame<Int, C, Any?> = joinWith(other, JoinType.RIGHT, onCollision, condition)

/** [joinWith] of the type [JoinType.FULL]. */
fun <C> DataFrame<*, C, *>.fullJoinWith(
    other: DataFrame<*, C, *>,
    onCollision: (C) -> C = ::collision,
    condition: (left: DataRow<*, C>, right: DataRow<*, C>) -> Boolean,
): DataFrame<Int, C, Any?> = joinWith(other, JoinType.FULL, onCollision, condition)

/**
 * The conditions of [joinWhere]: a column of the left data frame compared with one of the right, `"value" ge "lo"`;
 * all of them must hold. Values are compared as numbers (as doubles) when both columns hold numbers, else as [sortBy]
 * orders them (strings, dates…); a null (or NaN) matches nothing. [eq] pairs match equal values, as [join] does.
 *
 * @author Luc Girardin
 */
class JoinConditions<C> internal constructor() {
    internal val equal = ArrayList<Pair<C, C>>()
    internal val inequalities = ArrayList<Inequality<C>>()

    /** The comparison [op] of the column [left] of the left data frame with the column [right] of the right one. */
    internal class Inequality<C>(val left: C, val right: C, val op: Op)

    /** How the values are compared: less than, less than or equal, greater than, or greater than or equal. */
    internal enum class Op { LT, LE, GT, GE }

    /** The value of this column of the left equal to that of the [right] column of the right. */
    infix fun C.eq(right: C) {
        equal.add(this to right)
    }

    /** Left value < right value. */
    infix fun C.lt(right: C) {
        inequalities.add(Inequality(this, right, Op.LT))
    }

    /** Left value <= right value. */
    infix fun C.le(right: C) {
        inequalities.add(Inequality(this, right, Op.LE))
    }

    /** Left value > right value. */
    infix fun C.gt(right: C) {
        inequalities.add(Inequality(this, right, Op.GT))
    }

    /** Left value >= right value. */
    infix fun C.ge(right: C) {
        inequalities.add(Inequality(this, right, Op.GE))
    }
}

/**
 * The rows of this data frame and [other] for which all the [conditions] hold, comparisons of a column of each (as
 * Polars' join_where): `events.joinWhere(periods) { "time" ge "start"; "time" lt "end" }`. The same rows, in the same
 * order, as [joinWith] with the comparisons in a lambda, but without trying every pair: the rows of [other] grouped by
 * the values of the [JoinConditions.eq] pairs (hashed), sorted by the columns of the inequalities, each row of this
 * data frame looking up by binary search the rows that satisfy each inequality and testing the fewest against the
 * others. The columns of this data frame then all those of [other] ([onCollision] renaming a key in both); the [type]
 * says which rows are kept without a match, as in [joinWith]. A view, joined again after a change of either.
 */
fun <C> DataFrame<*, C, *>.joinWhere(
    other: DataFrame<*, C, *>,
    type: JoinType = JoinType.INNER,
    onCollision: (C) -> C = ::collision,
    conditions: JoinConditions<C>.() -> Unit,
): DataFrame<Int, C, Any?> {
    val c = JoinConditions<C>().apply(conditions)
    require(c.equal.isNotEmpty() || c.inequalities.isNotEmpty()) { "No condition to join on" }
    for ((l, r) in c.equal) { requireColumn(l); other.requireColumn(r) }
    for (q in c.inequalities) { requireColumn(q.left); other.requireColumn(q.right) }
    return JoinDataFrame(this, other, emptyList(), emptyList(), type, onCollision, rowMatch = { left, right -> rangeMatches(left, right, c) })
}

/**
 * Every row of this data frame with every row of [other] (a cartesian product), row i * other.rowCount + j joining
 * row i of this one with row j of [other]: a view computing the rows of both from that index. The columns of this data
 * frame then those of [other] ([onCollision] renaming a key in both).
 */
fun <C> DataFrame<*, C, *>.crossJoin(other: DataFrame<*, C, *>, onCollision: (C) -> C = ::collision): DataFrame<Int, C, Any?> =
    CrossJoinDataFrame(this, other, onCollision)

/** For each row of [left], the rows of [right] (in their order) for which the [conditions] of [joinWhere] hold. */
private fun <C> rangeMatches(left: DataFrame<*, C, *>, right: DataFrame<*, C, *>, conditions: JoinConditions<C>): Array<IntArray> {
    val n = left.rowCount
    val m = right.rowCount
    // the buckets of the right rows of equal keys (all of them in one without eq), numbered from 0, and that of each
    // left row (-1 for none)
    val bucketOfRight = IntArray(m)
    val bucketOfLeft: IntArray?
    var buckets: Int
    if (conditions.equal.isEmpty()) {
        bucketOfLeft = null
        buckets = if (m > 0) 1 else 0
    } else {
        val (heads, next) = joinHeads(left, right, conditions.equal.map { it.first }, conditions.equal.map { it.second })
        bucketOfRight.fill(-1)
        buckets = 0
        for (j in 0 until m) {
            if (bucketOfRight[j] >= 0) continue
            val b = buckets++
            var k = j
            while (k >= 0) { bucketOfRight[k] = b; k = next[k] }
        }
        bucketOfLeft = IntArray(n) { val h = heads[it]; if (h < 0) -1 else bucketOfRight[h] }
    }
    // the rows of each bucket, in their order (a counting sort by bucket)
    val bucketStarts = IntArray(buckets + 1)
    for (j in 0 until m) bucketStarts[bucketOfRight[j] + 1]++
    for (b in 0 until buckets) bucketStarts[b + 1] += bucketStarts[b]
    val byBucket = IntArray(m)
    run {
        val at = bucketStarts.copyOf(buckets)
        for (j in 0 until m) byBucket[at[bucketOfRight[j]]++] = j
    }
    val members = Array(buckets) { byBucket.copyOfRange(bucketStarts[it], bucketStarts[it + 1]) }
    val inequalities = conditions.inequalities
    val t = inequalities.size
    val keys = inequalities.map { comparableKeys(left, it.left, right, it.right) }
    val leftKeys = Array(t) { keys[it].first }
    val rightKeys = Array(t) { keys[it].second }
    val ops = IntArray(t) { inequalities[it].op.ordinal }
    // per bucket and inequality, its rows with a value sorted by it, and those values
    val sortedRows = Array(buckets) { b ->
        Array(t) { q ->
            val values = rightKeys[q]
            val rows = members[b].filter { !values[it].isNaN() }.toIntArray()
            val bits = LongArray(rows.size) { sortableBits(values[rows[it]]) }
            radixSort(rows, bits)
            rows
        }
    }
    val sortedValues = Array(buckets) { b -> Array(t) { q -> val rows = sortedRows[b][q]; DoubleArray(rows.size) { rightKeys[q][rows[it]] } } }
    // the buckets whose rows are in the same order by every inequality (as ranges that do not overlap, sorted by both
    // bounds): the rows that satisfy them all are those of the intersection of their ranges, none to test
    val aligned = BooleanArray(buckets) { b -> (1 until t).all { sortedRows[b][it].contentEquals(sortedRows[b][0]) } }
    val none = IntArray(0)
    fun matchesOf(i: Int, ranges: IntArray): IntArray {
        val b = if (bucketOfLeft == null) (if (buckets == 0) -1 else 0) else bucketOfLeft[i]
        if (b < 0) return none
        if (t == 0) return members[b]
        // the range of rows each inequality leaves in the sorted rows of the bucket: the right values y for which
        // x op y (x < y means y > x, a suffix of the sorted values…)
        var best = 0
        var from = 0
        var to = Int.MAX_VALUE
        for (q in 0 until t) {
            val x = leftKeys[q][i]
            if (x.isNaN()) return none
            val v = sortedValues[b][q]
            var f: Int
            var e: Int
            when (ops[q]) {
                0 -> { f = upperBound(v, x); e = v.size } // LT
                1 -> { f = lowerBound(v, x); e = v.size } // LE
                2 -> { f = 0; e = lowerBound(v, x) } // GT
                else -> { f = 0; e = upperBound(v, x) } // GE
            }
            ranges[2 * q] = f
            ranges[2 * q + 1] = e
            if (e - f < ranges[2 * best + 1] - ranges[2 * best]) best = q
            if (f > from) from = f
            if (e < to) to = e
        }
        val result: IntArray
        if (aligned[b]) {
            if (to <= from) return none
            result = sortedRows[b][0].copyOfRange(from, to)
        } else {
            val bestFrom = ranges[2 * best]
            val bestTo = ranges[2 * best + 1]
            if (bestTo <= bestFrom) return none
            val rows = sortedRows[b][best]
            val matched = IntArrayList()
            for (p in bestFrom until bestTo) {
                val j = rows[p]
                var ok = true
                for (q in 0 until t) {
                    if (q == best) continue
                    val x = leftKeys[q][i]
                    val y = rightKeys[q][j]
                    val holds = when (ops[q]) { 0 -> x < y; 1 -> x <= y; 2 -> x > y; else -> x >= y }
                    if (!holds) { ok = false; break }
                }
                if (ok) matched.add(j)
            }
            result = matched.toIntArray()
        }
        // in the order of the rows of the right, as a nested loop gives them
        var ascending = true
        for (k in 1 until result.size) if (result[k - 1] > result[k]) { ascending = false; break }
        if (!ascending) result.sort()
        return result
    }
    val result = arrayOfNulls<IntArray>(n)
    // the left rows in chunks, in parallel where [overChunks] is: each reads only what is computed above
    val chunks = when {
        n == 0 -> 1
        // in tests, chunks of a few rows
        ParallelGroups.forced -> minOf(n, 7)
        n >= 4096 && parallelProcessors > 1 -> (n / 2048).coerceIn(1, ParallelGroups.MAXIMUM_CHUNKS)
        else -> 1
    }
    overChunks(n, chunks) { _, from, to ->
        val ranges = IntArray(2 * maxOf(1, t))
        for (i in from until to) result[i] = matchesOf(i, ranges)
    }
    @Suppress("UNCHECKED_CAST")
    return result as Array<IntArray>
}

/** The first index of the sorted [values] whose value is not below [x]. */
private fun lowerBound(values: DoubleArray, x: Double): Int {
    var lo = 0
    var hi = values.size
    while (lo < hi) { val mid = (lo + hi) ushr 1; if (values[mid] < x) lo = mid + 1 else hi = mid }
    return lo
}

/** The first index of the sorted [values] whose value is above [x]. */
private fun upperBound(values: DoubleArray, x: Double): Int {
    var lo = 0
    var hi = values.size
    while (lo < hi) { val mid = (lo + hi) ushr 1; if (values[mid] <= x) lo = mid + 1 else hi = mid }
    return lo
}

/**
 * The values of the [leftColumn] of [left] and the [rightColumn] of [right] as doubles comparable with one another,
 * NaN for nulls (and NaNs): the numbers themselves if both hold numbers, else the ranks of the values among those of
 * both in the order of [sortBy].
 */
private fun <C> comparableKeys(left: DataFrame<*, C, *>, leftColumn: C, right: DataFrame<*, C, *>, rightColumn: C): Pair<DoubleArray, DoubleArray> {
    if (left.getColumnClass(leftColumn) in ColumnSlice.NUMERIC && right.getColumnClass(rightColumn) in ColumnSlice.NUMERIC) {
        return left.doublesOf(leftColumn, share = true).first to right.doublesOf(rightColumn, share = true).first
    }
    val l = left.readValues(leftColumn)
    val r = right.readValues(rightColumn)
    val comparator = UniversalComparator()
    val distinct = (l.asSequence() + r.asSequence()).filterNotNull().distinct().sortedWith(comparator).toList()
    val ranks = HashMap<Any, Double>()
    var rank = 0
    for (k in distinct.indices) {
        if (k > 0 && comparator.compare(distinct[k - 1], distinct[k]) != 0) rank++
        ranks[distinct[k]] = rank.toDouble()
    }
    return DoubleArray(l.size) { l[it]?.let { v -> ranks[v] } ?: Double.NaN } to DoubleArray(r.size) { r[it]?.let { v -> ranks[v] } ?: Double.NaN }
}

/** The rows of this data frame for which [condition] is true with a row of [other] at least, in their order. */
fun <R, C, V> DataFrame<R, C, V>.filterJoinWith(other: DataFrame<*, C, *>, condition: (left: DataRow<R, C>, right: DataRow<*, C>) -> Boolean): DataFrame<R, C, V> =
    matchingRowsWith(other, condition, true)

/** The rows of this data frame for which [condition] is false with every row of [other], in their order. */
fun <R, C, V> DataFrame<R, C, V>.excludeJoinWith(other: DataFrame<*, C, *>, condition: (left: DataRow<R, C>, right: DataRow<*, C>) -> Boolean): DataFrame<R, C, V> =
    matchingRowsWith(other, condition, false)

private fun <R, C, V> DataFrame<R, C, V>.matchingRowsWith(
    other: DataFrame<*, C, *>,
    condition: (DataRow<R, C>, DataRow<*, C>) -> Boolean,
    matching: Boolean,
): DataFrame<R, C, V> = RowsView(this, other) { df ->
    val others = other.dataRows().toList()
    val kept = IntArrayList()
    var i = 0
    for (row in df.dataRows()) {
        if (others.any { condition(row, it) } == matching) kept.add(i)
        i++
    }
    kept.toIntArray()
}

/**
 * The rows that a row of [other] matches on the columns [on] (or, if not [matching], none), each data frame matched as [prepared] makes
 * it, with the same rows, when they are chosen.
 */
internal fun <R, C, V> DataFrame<R, C, V>.matchingRows(
    other: DataFrame<*, C, *>,
    on: List<C>,
    matching: Boolean,
    prepared: (DataFrame<*, C, *>) -> DataFrame<*, C, *> = { it },
): DataFrame<R, C, V> {
    require(on.isNotEmpty()) { "No column to join on" }
    on.forEach { requireColumn(it); other.requireColumn(it) }
    // the rows are chosen again on any change of the two
    return RowsView(this, other) { df ->
        val heads = joinHeads(prepared(df), prepared(other), on, on).heads
        keptRows(heads, matching)
    }
}

/**
 * The rows whose head is a row (or, if not [matching], none), in their order: those of each chunk written from its start
 * on, then moved together.
 */
private fun keptRows(heads: IntArray, matching: Boolean): IntArray {
    val n = heads.size
    val rows = IntArray(n)
    val chunks = joinChunks(n)
    val sign = if (matching) 0 else 1
    val counts = overBlocks(n, chunks) { _, from, to ->
        val at = intArrayOf(from)
        inBlocks(from, to) { a, b -> at[0] = keepRows(heads, a, b, sign, rows, at[0]) }
        at[0] - from
    }
    if (chunks == 1) return if (counts[0] == n) rows else rows.copyOf(counts[0])
    val starts = IntArray(chunks + 1)
    for (c in 0 until chunks) starts[c + 1] = starts[c] + counts[c]
    if (starts[chunks] == n) return rows
    val kept = IntArray(starts[chunks])
    overChunks(n, chunks) { c, from, _ -> rows.copyInto(kept, starts[c], from, from + counts[c]) }
    return kept
}

/**
 * Puts the rows from [from] until [to] kept into [rows] from [at] on; the position after them. Each row written where the
 * next kept one goes and kept by moving on, rather than by a branch (mispredicted half the time when half the rows
 * match, at random).
 */
private fun keepRows(heads: IntArray, from: Int, to: Int, sign: Int, rows: IntArray, at: Int): Int {
    var k = at
    for (i in from until to) { rows[k] = i; k += (heads[i] ushr 31) xor 1 xor sign }
    return k
}

/**
 * For each row of [left], the first row of [right] with the same values in the columns [leftOn] (of the left) and
 * [rightOn] (of the right), numbers of different classes equal if exactly of the same value, -1 if none (a key with a null
 * matching none); then for each row of the right, the next one
 * of the same key (-1: none): the matching rows in their order.
 */
internal fun <C> joinHeads(left: DataFrame<*, C, *>, right: DataFrame<*, C, *>, leftOn: List<C>, rightOn: List<C>): JoinHeads {
    val exact = BooleanArray(rightOn.size) { areOfSeveralNumbers(left.getColumnClass(leftOn[it]), right.getColumnClass(rightOn[it])) }
    if (rightOn.size == 1) {
        val rightSlice = right.columnSlice(rightOn[0])
        if (rightSlice?.column is IntColumn) left.columnSlice(leftOn[0])?.let { leftSlice -> uniqueJoinHeads(leftSlice, rightSlice)?.let { return it } }
        // a key of integers on both sides (Int or Long): matched unboxed
        var rightIntegers = right.integerKeys(rightOn[0])
        var leftIntegers = if (rightIntegers != null || exact[0]) left.integerKeys(leftOn[0]) else null
        // integers on one side, on the other numbers (or values) of another class: only its whole ones match
        if (exact[0]) {
            if (leftIntegers == null && rightIntegers != null) leftIntegers = left.wholeKeys(leftOn[0])
            else if (rightIntegers == null && leftIntegers != null) rightIntegers = right.wholeKeys(rightOn[0])
        }
        if (rightIntegers != null && leftIntegers != null) return partitionedJoinHeads(leftIntegers, rightIntegers) ?: integerJoinHeads(leftIntegers, rightIntegers)
    }
    if (rightOn.size == 1) dictionaryJoinHeads(left, right, leftOn[0], rightOn[0], exact[0])?.let { return it }
    val rightKeys = rightOn.map { right.readValues(it) }
    val rightCount = right.rowCount
    val single = rightOn.size == 1
    fun key(k: Int, value: Any?): Any? = if (exact[k]) exactly(value) else value
    fun rightKey(i: Int): Any? = if (single) key(0, rightKeys[0][i]) else List(rightKeys.size) { key(it, rightKeys[it][i]) }
    val firsts = FirstRows(rightCount)
    val next = noRows(rightCount)
    // the last one first
    inBlocks(0, rightCount) { from, to -> for (k in from until to) { val i = rightCount - 1 - k; next[i] = firsts.put(rightKey(i), i) } }
    val leftCount = left.rowCount
    val leftSlice = if (single) left.columnSlice(leftOn[0]) else null
    val dictionary = leftSlice?.column as? DictionaryColumn<*>
    if (leftSlice != null && dictionary != null) {
        // looked up once per distinct value, in chunks (the map only read: from any thread)
        val distinct = dictionary.dictionary
        val byCode = IntArray(distinct.size)
        // (not in blocks: the time of a lookup, bound by the memory, does not tell when it is compiled)
        overChunks(distinct.size, fineChunksOf(distinct.size)) { _, from, to -> for (code in from until to) byCode[code] = firsts[key(0, distinct[code])] }
        return headsInChunks(leftCount) { i ->
            val a = leftSlice.address(i)
            val code = if (a < 0) -1 else dictionary.codes[a]
            if (code < 0) -1 else byCode[code]
        }.let { JoinHeads(it, next, rightCount) }
    } else {
        val leftKeys = leftOn.map { left.readValues(it) }
        // the map only read: from any thread
        return headsInChunks(leftCount) { i ->
            if (single) {
                leftKeys[0][i]?.let { firsts[key(0, it)] } ?: -1
            } else {
                val keys = List(leftKeys.size) { key(it, leftKeys[it][i]) }
                if (keys.any { it == null }) -1 else firsts[keys]
            }
        }.let { JoinHeads(it, next, rightCount) }
    }
}

/** As [readIntegers], also of a [column] of the class Int or Long that is not held so, as that of a join of keys of both sides. */
private fun <C> DataFrame<*, C, *>.integerKeys(column: C): Pair<LongArray, BooleanArray?>? {
    readIntegers(column)?.let { return it }
    if (getColumnClass(column).let { it != Int::class && it != Long::class }) return null
    val values = readValues(column)
    // others can be held in it as they are; in JavaScript 2.5 is an Int too
    if (!values.all { it == null || it is Long || (it is Int && it.toDouble() == it.toLong().toDouble()) }) return null
    return LongArray(values.size) { (values[it] as Number?)?.toLong() ?: 0L } to if (null in values) BooleanArray(values.size) { values[it] == null } else null
}

/**
 * The first row of each key of [capacity] rows at most, keys equal by [Any.equals] as in a HashMap: an open-addressing
 * table of the rows (no boxed row numbers, no entries; sized once), read from any thread once built.
 */
private class FirstRows(capacity: Int) {
    private val keys = arrayOfNulls<Any?>(capacity)
    private val hashes = IntArray(capacity)
    private var size = 0
    // the index + 1 in keys of the key in each slot, 0 if free; at most half full
    private val table = IntArray(tableSize(capacity))
    private val rows = IntArray(capacity)

    /** Puts [row] as the first row of [key], returning the row it was before (-1: none). */
    fun put(key: Any?, row: Int): Int {
        val h = key.hashCode()
        val mask = table.size - 1
        var slot = mix(h) and mask
        while (true) {
            val entry = table[slot]
            if (entry == 0) break
            val e = entry - 1
            if (hashes[e] == h && keys[e] == key) {
                val before = rows[e]
                rows[e] = row
                return before
            }
            slot = (slot + 1) and mask
        }
        keys[size] = key
        hashes[size] = h
        rows[size] = row
        table[slot] = ++size
        return -1
    }

    /** The first row of [key], -1 if none. */
    operator fun get(key: Any?): Int {
        val h = key.hashCode()
        val mask = table.size - 1
        var slot = mix(h) and mask
        while (true) {
            val entry = table[slot]
            if (entry == 0) return -1
            val e = entry - 1
            if (hashes[e] == h && keys[e] == key) return rows[e]
            slot = (slot + 1) and mask
        }
    }

    private fun mix(h: Int): Int = (h * -0x61c88647).let { it xor (it ushr 16) }

    /** The power of two from twice [capacity]. */
    private fun tableSize(capacity: Int): Int {
        var size = 4
        while (size < 2L * capacity) size *= 2
        return size
    }
}

/**
 * [joinHeads] for a key held in a dictionary on both sides: the first and next rows of each code of the right from its
 * codes, the codes of the right by value from its dictionary, and each distinct value of the left looked up once, in
 * chunks (the map only read: from any thread); the values compared by [exactly] if [exact]. Null if not so held, or if two
 * values of the dictionary of the right are then the same.
 */
private fun <C> dictionaryJoinHeads(left: DataFrame<*, C, *>, right: DataFrame<*, C, *>, leftOn: C, rightOn: C, exact: Boolean): JoinHeads? {
    val leftSlice = left.columnSlice(leftOn) ?: return null
    val rightSlice = right.columnSlice(rightOn) ?: return null
    val l = leftSlice.column as? DictionaryColumn<*> ?: return null
    val r = rightSlice.column as? DictionaryColumn<*> ?: return null
    if (exact && r.dictionary.mapTo(HashSet()) { exactly(it) }.size < r.dictionary.size) return null
    val rightCount = rightSlice.size
    val firstOfCode = noRows(r.dictionary.size)
    val lastOfCode = IntArray(r.dictionary.size)
    val next = noRows(rightCount)
    val severalRows = BooleanArray(1)
    val rightCodes = r.codes
    inBlocks(0, rightCount) { from, to ->
        var several = false
        for (j in from until to) {
            val a = rightSlice.address(j)
            val code = if (a < 0) -1 else rightCodes[a]
            if (code < 0) continue
            if (firstOfCode[code] < 0) firstOfCode[code] = j else { next[lastOfCode[code]] = j; several = true }
            lastOfCode[code] = j
        }
        if (several) severalRows[0] = true
    }
    // the dictionary's values distinct: one code each
    val codeOf = HashMap<Any?, Int>(r.dictionary.size * 2)
    for (code in r.dictionary.indices) if (firstOfCode[code] >= 0) codeOf[r.dictionary[code].let { if (exact) exactly(it) else it }] = code
    val leftValues = l.dictionary
    val byCode = IntArray(leftValues.size)
    overChunks(leftValues.size, fineChunksOf(leftValues.size)) { _, from, to ->
        for (code in from until to) byCode[code] = codeOf[leftValues[code].let { if (exact) exactly(it) else it }]?.let { firstOfCode[it] } ?: -1
    }
    val leftCodes = l.codes
    return headsInChunks(leftSlice.size) { i ->
        val a = leftSlice.address(i)
        val code = if (a < 0) -1 else leftCodes[a]
        if (code < 0) -1 else byCode[code]
    }.let { JoinHeads(it, if (severalRows[0]) next else null, rightCount) }
}

/** The chunks of [n] lookups in a map: in parallel from [ParallelGroups.minimumRows] / 8. */
private fun fineChunksOf(n: Int): Int = if (n > 0 && (ParallelGroups.forced || (n >= ParallelGroups.minimumRows / 8 && parallelProcessors > 1))) ParallelGroups.chunks(n * 8).coerceAtMost(maxOf(1, n)) else 1

/** [joinHeads] for a key of integers on both sides (an Int equal to a Long of the same value): no boxing. */
private fun integerJoinHeads(left: Pair<LongArray, BooleanArray?>, right: Pair<LongArray, BooleanArray?>): JoinHeads {
    val (rightValues, rightNulls) = right
    val rightCount = rightValues.size
    val (leftValues, leftNulls) = left
    val next = noRows(rightCount)
    var min = Long.MAX_VALUE
    var max = Long.MIN_VALUE
    for (j in 0 until rightCount) {
        if (rightNulls != null && rightNulls[j]) continue
        val v = rightValues[j]
        if (v < min) min = v
        if (v > max) max = v
    }
    // (max - min negative: overflowed, the keys spread over almost all of Long)
    if (max >= min && max - min in 0 until 2L * rightCount + 1024) {
        // keys within a range not much wider than their number: the first and last row of each key at key - min
        val range = (max - min + 1).toInt()
        val firsts = noRows(range)
        val lasts = IntArray(range)
        for (j in 0 until rightCount) {
            if (rightNulls != null && rightNulls[j]) continue
            val k = (rightValues[j] - min).toInt()
            if (firsts[k] < 0) firsts[k] = j else next[lasts[k]] = j
            lasts[k] = j
        }
        val heads = headsInChunks(leftValues.size) { i ->
            val v = leftValues[i]
            if ((leftNulls != null && leftNulls[i]) || v < min || v > max) -1 else firsts[(v - min).toInt()]
        }
        return JoinHeads(heads, next, rightCount)
    }
    // else each distinct key of the right numbered as it first appears, with its first and last row
    val ids = LongIntMap(rightCount)
    val firsts = IntArrayList(16)
    val lasts = IntArrayList(16)
    for (j in 0 until rightCount) {
        if (rightNulls != null && rightNulls[j]) continue
        val count = firsts.size
        val id = ids.getOrPut(rightValues[j], count)
        if (id == count) {
            firsts.add(j)
            lasts.add(j)
        } else {
            next[lasts[id]] = j
            lasts[id] = j
        }
    }
    val heads = headsInChunks(leftValues.size) { i ->
        if (leftNulls != null && leftNulls[i]) -1 else ids.get(leftValues[i]).let { id -> if (id < 0) -1 else firsts[id] }
    }
    return JoinHeads(heads, next, rightCount)
}

private fun <C> collision(column: C): C =
    throw IllegalArgumentException("Column $column is in both data frames: pass onCollision to rename it")

// ---------------------------------------------------------------------------------------------------------------------
// Copies

/**
 * A copy of the data frame in memory ([materialize]) that follows its changes: copied again when next read after any
 * change, which it tells its listeners. For a view whose values are costly to read (a join, a column computed) and
 * read often (drawn at every frame), while its source changes now and then.
 */
fun <R, C> DataFrame<R, C, *>.cache(): DataFrame<R, C, Any?> = CachedDataFrame(this)

// ---------------------------------------------------------------------------------------------------------------------
// The views

/**
 * A view that can be told that a source changed before the event of the source reaches it ([forget]): for the views that
 * others read together, which would else see some of them as they were.
 *
 * @author Luc Girardin
 */
internal interface Forgetful {
    /** Drops what is kept, to be computed again when next read, without telling the listeners: the event will. */
    fun forget()
}

/**
 * A view of [sources] that follows their changes: its rows and columns ([layout]) are computed when first needed and
 * again after any change of a source that is not only of values, which it tells its listeners.
 *
 * @author Luc Girardin
 */
internal abstract class DerivedDataFrame<R, C, L : Any>(private val sources: List<DataFrame<*, *, *>>) : AbstractDataFrame<R, C, Any?>(), Forgetful {
    private var cached: L? = null

    // held here: the sources only hold it weakly
    private val listener = object : DataFrameListener<Any?, Any?> {
        override fun dataFrameChanged(event: DataFrameEvent<Any?, Any?>) {
            val structure = event.isStructureChanged || !valuesOnly
            if (structure || holdsValues) cached = null
            sourceChanged()
            @Suppress("UNCHECKED_CAST")
            notifyDataFrameChanged(
                when {
                    // the rows of the view are those of its source: say which changed, and how
                    sameRows -> DataFrameEvent(event.affectedRows as Iterable<R>?, null, structure, event.kind)
                    structure -> DataFrameEvent(emptyList(), emptyList(), true)
                    else -> DataFrameEvent(null, null, false, event.kind)
                }
            )
        }
    }

    override fun forget() {
        cached = null
        sourceChanged()
    }

    override val isStill: Boolean get() = sources.all { (it as? AbstractDataFrame<*, *, *>)?.isStill == true }
    override val canChange: Boolean get() = sources.any { it.canChange }

    /** Called on any change of a source, before the listeners are told: to drop what the view keeps of its values. */
    protected open fun sourceChanged() {}

    /** Whether a change of values only keeps the [layout] (true unless it depends on the values). */
    protected open val valuesOnly: Boolean get() = true

    /** Whether the [layout] holds values, computed again on any change. */
    protected open val holdsValues: Boolean get() = false

    /** Whether the rows of the view are those of its only source, the same keys in the same order. */
    protected open val sameRows: Boolean get() = false

    init {
        @Suppress("UNCHECKED_CAST")
        for (source in sources) (source as DataFrame<Any?, Any?, Any?>).addWeakDataFrameListener(listener)
    }

    protected abstract fun computeLayout(): L

    protected val layout: L get() = cached ?: computeLayout().also { cached = it }
}

private class RenamedDataFrame<R, C, V>(private val source: DataFrame<R, C, V>, renames: Map<C, C>) :
    DerivedDataFrame<R, C, RenamedDataFrame.Layout<C>>(listOf(source)), SlicedDataFrame<C> {
    /** The columns, and the key in the source of each that is renamed or not. */
    class Layout<C>(val columns: UniqueIndex<C>, val original: Map<C, C>)

    private val renames = renames.onEach { source.requireColumn(it.key) }

    override val sameRows: Boolean get() = true

    override fun computeLayout(): Layout<C> {
        val keys = source.columns().map { renames[it] ?: it }
        require(keys.toSet().size == keys.size) { "Renaming gives the same key to two columns: $keys" }
        return Layout(DefaultUniqueIndex(keys.toMutableList()), source.columns().associateBy { renames[it] ?: it })
    }

    private fun original(column: C): C = layout.original[column] ?: throw IllegalArgumentException("No column $column")

    override val rowIndex: UniqueIndex<R> get() = source.rowIndex
    override val columnIndex: UniqueIndex<C> get() = layout.columns
    override fun getRowClass(row: R): KClass<*>? = source.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = source.getColumnClass(original(column))
    override fun getColumnName(column: C): String? = if (column in renames.values) column?.toString() else source.getColumnName(original(column))
    override fun isAvailable(column: C): Boolean = source.isAvailable(original(column))
    override fun getValueAt(row: R, column: C): Any? = source.getValueAt(row, original(column))
    override fun columnSlice(column: C): ColumnSlice? = layout.original[column]?.let { source.columnSlice(it) }
}

private class AddedColumnDataFrame<R, C>(
    private val source: DataFrame<R, C, *>,
    private val column: C,
    private val type: KClass<*>,
    private val compute: (DataRow<R, C>) -> Any?,
) : DerivedDataFrame<R, C, UniqueIndex<C>>(listOf(source)), SlicedDataFrame<C> {
    override fun computeLayout(): UniqueIndex<C> = DefaultUniqueIndex((source.columns().filter { it != column } + column).toMutableList())

    override val sameRows: Boolean get() = true

    override val rowIndex: UniqueIndex<R> get() = source.rowIndex
    override val columnIndex: UniqueIndex<C> get() = layout
    override fun getRowClass(row: R): KClass<*>? = source.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = if (column == this.column) type else source.getColumnClass(column)
    override fun getColumnName(column: C): String? = if (column == this.column) column?.toString() else source.getColumnName(column)
    override fun getValueAt(row: R, column: C): Any? =
        if (column == this.column) compute(DataRow(source, row)) else source.getValueAt(row, column)

    // the values of the column computed for every row when asked at once, kept until the source changes
    private var computed: DataColumn<*>? = null

    override fun sourceChanged() {
        computed = null
    }

    override fun columnSlice(column: C): ColumnSlice? {
        if (column != this.column) return source.columnSlice(column)
        val values = computed ?: DataColumnBuilder(type, source.rowCount, lenient = true).apply {
            val reader = RowReader(source)
            for (i in 0 until source.rowCount) add(compute(DataRow(source, DataRow.NO_KEY, i, reader)))
        }.build().also { computed = it }
        return ColumnSlice(values, null)
    }
}

/** The data frame with its columns in [types] of that class: their numbers converted, their other values as they are. */
internal fun <R, C> DataFrame<R, C, *>.withTypes(types: Map<C, KClass<*>>): DataFrame<R, C, Any?> = TypedDataFrame(this, types)

private class TypedDataFrame<R, C>(private val source: DataFrame<R, C, *>, private val types: Map<C, KClass<*>>) :
    DerivedDataFrame<R, C, Unit>(listOf(source)), SlicedDataFrame<C> {
    // the columns converted when read at once, kept until the source changes
    private val converted = HashMap<C, DataColumn<*>>()

    override val sameRows: Boolean get() = true

    override fun sourceChanged() {
        converted.clear()
    }

    override fun computeLayout() {}

    override val rowIndex: UniqueIndex<R> get() = source.rowIndex
    override val columnIndex: UniqueIndex<C> get() = source.columnIndex
    override fun getRowClass(row: R): KClass<*>? = source.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = types[column] ?: source.getColumnClass(column)
    override fun getColumnName(column: C): String? = source.getColumnName(column)
    override fun isAvailable(column: C): Boolean = source.isAvailable(column)
    override fun getValueAt(row: R, column: C): Any? {
        val value = source.getValueAt(row, column)
        return if (value !is Number) value else when (types[column]) {
            Double::class -> value.toDouble()
            Long::class -> value.toLong()
            else -> value
        }
    }

    override fun columnSlice(column: C): ColumnSlice? {
        val type = types[column] ?: return source.columnSlice(column)
        val values = converted.getOrPut(column) {
            DataColumnBuilder(type, source.rowCount, lenient = true).apply { for (value in source.readValues(column)) add(value) }.build()
        }
        return ColumnSlice(values, null)
    }
}

private class ConcatDataFrame<C>(private val parts: List<DataFrame<*, C, *>>) : DerivedDataFrame<Int, C, ConcatDataFrame.Layout<C>>(parts), SlicedDataFrame<C> {
    // the columns concatenated when read at once, kept until a part changes
    private val concatenated = HashMap<C, DataColumn<*>>()

    override fun sourceChanged() {
        concatenated.clear()
    }

    /**
     * The values of the parts one after the other, as a column of its own (copied once, then kept): unboxed when the
     * parts hold the column so, null in the rows of a part that does not have it.
     */
    override fun columnSlice(column: C): ColumnSlice? {
        if (!columnIndex.contains(column)) return null
        concatenated[column]?.let { return ColumnSlice(it, null) }
        val n = layout.offsets.last()
        unboxed(column, n)?.let { return ColumnSlice(it.also { concatenated[column] = it }, null) }
        val type = getColumnClass(column)
        val builder = DataColumnBuilder(type, n, lenient = true)
        for (part in parts) {
            if (!part.columnIndex.contains(column)) {
                repeat(part.rowCount) { builder.add(null) }
                continue
            }
            for (value in part.readValues(column)) builder.add(value)
        }
        return ColumnSlice(builder.build().also { concatenated[column] = it }, null)
    }

    /**
     * The values of the parts one after the other without boxing them, where every part that has the [column] gives it
     * as a slice of a column of the same kind (doubles, integers, longs, booleans, or strings in dictionaries, merged);
     * null otherwise.
     */
    private fun unboxed(column: C, n: Int): DataColumn<*>? {
        val slices = parts.map { part -> if (part.columnIndex.contains(column)) part.columnSlice(column) ?: return null else null }
        val held = slices.mapNotNull { it?.column }
        val first = held.firstOrNull() ?: return null
        if (held.any { it::class != first::class || it.type != first.type }) return null
        val offsets = layout.offsets
        // every part a whole column without nulls: its values copied at once, no null
        if (slices.all { it != null && it.addresses == null && !hasNulls(it.column) }) {
            fun <A> copied(array: (DataColumn<*>) -> A, make: (Int) -> A, copy: (from: A, into: A, at: Int, f: Int, t: Int) -> Unit): A {
                val into = make(n)
                // in chunks (in parallel where [overChunks] is) of each part
                for (p in slices.indices) {
                    val from = array(slices[p]!!.column)
                    val size = offsets[p + 1] - offsets[p]
                    overChunks(size, doubleChunks(size)) { _, f, t -> copy(from, into, offsets[p], f, t) }
                }
                return into
            }
            when (first) {
                is DoubleColumn -> return DoubleColumn(copied({ (it as DoubleColumn).values }, ::DoubleArray) { from, into, at, f, t -> from.copyInto(into, at + f, f, t) })
                is IntColumn -> return IntColumn(copied({ (it as IntColumn).values }, ::IntArray) { from, into, at, f, t -> from.copyInto(into, at + f, f, t) })
                is LongColumn -> return LongColumn(copied({ (it as LongColumn).values }, ::LongArray) { from, into, at, f, t -> from.copyInto(into, at + f, f, t) })
                is BooleanColumn -> return BooleanColumn(copied({ (it as BooleanColumn).values }, ::BooleanArray) { from, into, at, f, t -> from.copyInto(into, at + f, f, t) })
                else -> {}
            }
        }
        // not for codes, which tell the nulls themselves
        val nulls = if (first is DictionaryColumn<*>) BooleanArray(0) else BooleanArray(n)
        val mask = { flagMask(nulls) }
        return when (first) {
            is DoubleColumn -> DoubleArray(n).let { v -> fillConcatenated(slices, offsets, nulls) { i, c, a -> v[i] = (c as DoubleColumn).values[a] }; DoubleColumn(v, mask()) }
            is IntColumn -> IntArray(n).let { v -> fillConcatenated(slices, offsets, nulls) { i, c, a -> v[i] = (c as IntColumn).values[a] }; IntColumn(v, mask()) }
            is LongColumn -> LongArray(n).let { v -> fillConcatenated(slices, offsets, nulls) { i, c, a -> v[i] = (c as LongColumn).values[a] }; LongColumn(v, mask()) }
            is BooleanColumn -> BooleanArray(n).let { v -> fillConcatenated(slices, offsets, nulls) { i, c, a -> v[i] = (c as BooleanColumn).values[a] }; BooleanColumn(v, mask()) }
            is DictionaryColumn<*> -> {
                // the dictionaries merged: the code of each value of each in the merged one
                val dictionary = ArrayList<Any?>()
                val index = HashMap<Any?, Int>()
                val recoded = HashMap<DataColumn<*>, IntArray>()
                for (c in held) {
                    val d = (c as DictionaryColumn<*>).dictionary
                    val _ = recoded.getOrPut(c) { IntArray(d.size) { k -> index.getOrPut(d[k]) { dictionary.add(d[k]); dictionary.size - 1 } } }
                }
                val codes = IntArray(n)
                for (p in slices.indices) {
                    val slice = slices[p]
                    if (slice == null) { codes.fill(-1, offsets[p], offsets[p + 1]); continue }
                    val c = slice.column as DictionaryColumn<*>
                    val map = recoded.getValue(c)
                    val from = offsets[p]
                    val source = c.codes
                    // codes kept in the merged dictionary (the first part's, a part with the same dictionary): copied
                    var identity = true
                    for (k in map.indices) if (map[k] != k) { identity = false; break }
                    val size = offsets[p + 1] - from
                    if (slice.addresses == null && identity) {
                        overChunks(size, doubleChunks(size)) { _, f, t -> source.copyInto(codes, from + f, f, t) }
                    } else if (slice.addresses == null) {
                        overChunks(size, doubleChunks(size)) { _, f, t ->
                            for (i in f until t) { val code = source[i]; codes[from + i] = if (code >= 0) map[code] else -1 }
                        }
                    } else for (i in 0 until size) {
                        val a = slice.address(i)
                        codes[from + i] = if (a >= 0 && source[a] >= 0) map[source[a]] else -1
                    }
                }
                DictionaryColumn(codes, dictionary, first.type)
            }
            else -> null
        }
    }

    /** Where the rows of each part start, the columns of all of them, and the class of each. */
    class Layout<C>(val offsets: IntArray, val columns: UniqueIndex<C>, val classes: Map<C, KClass<*>>)

    override fun computeLayout(): Layout<C> {
        val offsets = IntArray(parts.size + 1)
        for (i in parts.indices) offsets[i + 1] = offsets[i] + parts[i].rowCount
        val classes = LinkedHashMap<C, KClass<*>>()
        for (part in parts) {
            for (column in part.columns()) {
                val type = part.getColumnClass(column)
                val known = classes[column]
                classes[column] = if (known == null || known == type) type else Any::class
            }
        }
        return Layout(offsets, DefaultUniqueIndex(classes.keys.toMutableList()), classes)
    }

    override val rowIndex: UniqueIndex<Int> get() = IntegerRangeUniqueIndex(0, layout.offsets.last() - 1)
    override val columnIndex: UniqueIndex<C> get() = layout.columns
    override fun getRowClass(row: Int): KClass<*>? = null
    override fun getColumnClass(column: C): KClass<*> = layout.classes[column] ?: Any::class
    override fun getColumnName(column: C): String? =
        parts.firstOrNull { it.columnIndex.contains(column) }?.getColumnName(column) ?: column?.toString()

    override fun getValueAt(row: Int, column: C): Any? {
        val offsets = layout.offsets
        // the last part that starts at or before the row (past the empty parts that start at the same row)
        var low = 0
        var high = parts.size - 1
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (offsets[middle] <= row) low = middle else high = middle - 1
        }
        val p = low
        val part = parts[p]
        if (!part.columnIndex.contains(column)) return null
        @Suppress("UNCHECKED_CAST")
        return (part as DataFrame<Any?, C, *>).getValueAt(part.getRowKey(row - offsets[p]), column)
    }
}

/** Whether the [column] (of doubles, integers, longs or booleans) has a null. */
private fun hasNulls(column: DataColumn<*>): Boolean = when (column) {
    is DoubleColumn -> column.nulls != null
    is IntColumn -> column.nulls != null
    is LongColumn -> column.nulls != null
    is BooleanColumn -> column.nulls != null
    else -> true
}

/**
 * Calls [set] with the index in the concatenation, the column and the address of every value of the [slices] (one per
 * part, null for a part without the column: its rows null) that is not null, the parts starting at the [offsets];
 * marks the others in [nulls].
 */
private inline fun fillConcatenated(slices: List<ColumnSlice?>, offsets: IntArray, nulls: BooleanArray, set: (index: Int, column: DataColumn<*>, address: Int) -> Unit) {
    for (p in slices.indices) {
        val slice = slices[p]
        val from = offsets[p]
        val size = offsets[p + 1] - from
        if (slice == null) {
            for (i in 0 until size) nulls[from + i] = true
            continue
        }
        val column = slice.column
        for (i in 0 until size) {
            val a = slice.address(i)
            if (a < 0 || column.isNull(a)) nulls[from + i] = true else set(from + i, column, a)
        }
    }
}

/** The joined data frame, which fails before it makes more than [rows] rows. */
internal fun <C> DataFrame<Int, C, Any?>.withAtMost(rows: Int): DataFrame<Int, C, Any?> = also { (it as JoinDataFrame).mostRows = rows }

private class JoinDataFrame<C>(
    private val left: DataFrame<*, C, *>,
    private val right: DataFrame<*, C, *>,
    private val leftOn: List<C>,
    private val rightOn: List<C>,
    private val type: JoinType,
    private val onCollision: (C) -> C,
    /** Rows matched by this condition rather than by the columns [leftOn] and [rightOn] (then empty). */
    private val condition: ((DataRow<*, C>, DataRow<*, C>) -> Boolean)? = null,
    /** Rows matched as of their keys ([mergeAsof]): each left row with at most one right row. */
    private val asof: AsofMatch<C>? = null,
    /** Rows matched by their geometries ([sjoin], [sjoinNearest]). */
    private val spatial: GeometryMatch<C>? = null,
    /** A column added with the distance of each pair of rows, as the [spatial] match gives them. */
    private val distanceInto: C? = null,
    /**
     * The key of a column of the left data frame (not joined on) that is also in the right one (and is not joined on
     * there), as pandas renames both of them; null to keep the left ones as they are, only those of the right renamed.
     */
    private val onLeftCollision: ((C) -> C)? = null,
    /** Rows matched by this function ([joinWhere]): for each left row, the right rows it joins, in their order. */
    private val rowMatch: ((DataFrame<*, C, *>, DataFrame<*, C, *>) -> Array<IntArray>)? = null,
) : DerivedDataFrame<Int, C, JoinDataFrame.Layout<C>>(listOf(left, right)), SlicedDataFrame<C> {
    var mostRows: Int = Int.MAX_VALUE

    /** Row i joins the left row of address leftRows[i] with the right one of rightRows[i] (-1: none). */
    class Layout<C>(
        /** Null where every left row is there once, in its order. */
        val leftRows: IntArray?,
        val rightRows: IntArray,
        val columns: UniqueIndex<C>,
        val fromRight: Map<C, C>,
        val leftOnly: Boolean,
        /** The columns of the left renamed ([onLeftCollision]): their keys in the join to their keys in the left. */
        val fromLeft: Map<C, C> = emptyMap(),
        /** The distance of each row's pair ([distanceInto]), NaN where unpaired. */
        val distances: DoubleColumn? = null,
        /** The classes of the columns of keys that are not those of the left ([keyClasses]). */
        val keyClasses: Map<C, KClass<*>> = emptyMap(),
    )

    init {
        require(leftOn.size == rightOn.size && (condition != null || rowMatch != null || leftOn.isNotEmpty())) { "No column to join on" }
        leftOn.forEach { left.requireColumn(it) }
        rightOn.forEach { right.requireColumn(it) }
        asof?.validate(left, right)
    }

    // which rows match depends on the values
    override val valuesOnly: Boolean get() = false

    /**
     * Where rows of the right only are kept, the classes of the columns of keys whose numbers are of another class on the
     * right than on the left: one that holds both ([exactClass]).
     */
    private fun keyClasses(): Map<C, KClass<*>> {
        if (type != JoinType.RIGHT && type != JoinType.FULL) return emptyMap()
        val classes = HashMap<C, KClass<*>>()
        for (k in leftOn.indices) {
            if (leftOn[k] !in classes) exactClass(left.getColumnClass(leftOn[k]), right.getColumnClass(rightOn[k]))?.let { classes[leftOn[k]] = it }
        }
        return classes
    }

    override fun computeLayout(): Layout<C> {
        val keepLeft = type == JoinType.LEFT || type == JoinType.FULL
        val keepRight = type == JoinType.RIGHT || type == JoinType.FULL
        val matched = if (keepRight) BooleanArray(right.rowCount) else null
        // of the joins whose pairs are not made at once
        val capacity = if (condition != null || spatial != null || rowMatch != null) left.rowCount else 0
        val leftRows = IntArrayList(capacity)
        val rightRows = IntArrayList(capacity)
        fun pair(i: Int, j: Int) {
            leftRows.add(i)
            rightRows.add(j)
            if (j >= 0) matched?.set(j, true)
        }
        val distances = if (distanceInto != null) DoubleArrayList(left.rowCount) else null
        // the pairs of a join on equal keys, made at once
        var equi: JoinPairs? = null
        if (spatial != null) {
            val pairs = spatial.match(left, right)
            val matches = pairs.matches
            for (i in matches.indices) {
                if (matches[i].isEmpty()) {
                    if (keepLeft) { pair(i, -1); distances?.add(Double.NaN) }
                } else {
                    for (k in matches[i].indices) { pair(i, matches[i][k]); distances?.add(pairs.distances?.get(i)?.get(k) ?: Double.NaN) }
                }
            }
        } else if (rowMatch != null) {
            val matches = rowMatch.invoke(left, right)
            for (i in matches.indices) {
                if (matches[i].isEmpty()) {
                    if (keepLeft) pair(i, -1)
                } else {
                    for (j in matches[i]) pair(i, j)
                }
            }
        } else if (asof != null) {
            // every left row, in its order, with its match (or none)
            val matches = asof.match(left, right)
            equi = if (keepLeft && matched == null) JoinPairs(null, matches) else {
                for (i in matches.indices) if (matches[i] >= 0 || keepLeft) pair(i, matches[i])
                null
            }
        } else if (condition == null) {
            equi = joinPairs(joinHeads(left, right, leftOn, rightOn), keepLeft, matched, mostRows)
        } else {
            // every pair of rows tried, as Kotlin DataFrame's joinWith
            val others = right.dataRows().toList()
            var i = 0
            for (row in left.dataRows()) {
                var any = false
                for (j in others.indices) {
                    if (condition(row, others[j])) {
                        pair(i, j)
                        any = true
                    }
                }
                if (!any && keepLeft) pair(i, -1)
                i++
            }
        }
        var leftOnly = true
        // null: every left row once, in its order
        var leftArray = if (equi != null) equi.left else leftRows.toIntArray()
        var rightArray = equi?.right ?: rightRows.toIntArray()
        if (matched != null) {
            var unmatched = 0
            for (j in matched.indices) if (!matched[j]) unmatched++
            if (unmatched > 0) {
                var r = rightArray.size
                val all = leftArray?.copyOf(r + unmatched) ?: IntArray(r + unmatched) { it }
                leftArray = all
                rightArray = rightArray.copyOf(r + unmatched)
                for (j in matched.indices) {
                    if (!matched[j]) {
                        all[r] = -1
                        rightArray[r] = j
                        r++
                        distances?.add(Double.NaN)
                    }
                }
                leftOnly = false
            }
        }
        val fromLeft = LinkedHashMap<C, C>()
        val keys = if (onLeftCollision == null) left.columns().toMutableList() else {
            val rightColumns = right.columns().filter { it !in rightOn }.toSet()
            left.columns().map { column ->
                if (column in leftOn || column !in rightColumns) column else onLeftCollision(column).also { fromLeft[it] = column }
            }.toMutableList()
        }
        val fromRight = LinkedHashMap<C, C>()
        for (column in right.columns()) {
            if (column in rightOn) continue
            // In both: the left one is in the join as it is, or renamed (fromLeft)
            val key = if (column in keys || column in fromLeft.values) onCollision(column) else column
            require(key !in keys) { "Column $key is in both data frames" }
            keys.add(key)
            fromRight[key] = column
        }
        if (distanceInto != null) {
            require(distanceInto !in keys) { "Column $distanceInto is already in the join" }
            keys.add(distanceInto)
        }
        val distanceColumn = distances?.toDoubleArray()?.let { d -> DoubleColumn(d, NullMask.of(d.size) { d[it].isNaN() }) }
        require(keys.toSet().size == keys.size) { "The join would have a column twice: $keys" }
        return Layout(leftArray, rightArray, DefaultUniqueIndex(keys), fromRight, leftOnly, fromLeft, distanceColumn, keyClasses())
    }

    override val rowIndex: UniqueIndex<Int> get() = IntegerRangeUniqueIndex(0, layout.rightRows.size - 1)
    override val columnIndex: UniqueIndex<C> get() = layout.columns
    override fun getRowClass(row: Int): KClass<*>? = null

    override fun getColumnClass(column: C): KClass<*> =
        if (distanceInto != null && column == distanceInto) Double::class
        else layout.fromRight[column]?.let { right.getColumnClass(it) } ?: layout.keyClasses[column] ?: left.getColumnClass(layout.fromLeft[column] ?: column)

    override fun getColumnName(column: C): String? {
        if (distanceInto != null && column == distanceInto) return column.toString()
        if (column in layout.fromLeft) return column?.toString()
        val original = layout.fromRight[column]
        return when {
            original == null -> left.getColumnName(column)
            original == column -> right.getColumnName(column)
            else -> column?.toString()
        }
    }

    override fun getValueAt(row: Int, column: C): Any? {
        val layout = layout
        if (distanceInto != null && column == distanceInto) return layout.distances!![row]
        val original = layout.fromRight[column]
        return if (original != null) {
            val address = layout.rightRows[row]
            @Suppress("UNCHECKED_CAST")
            if (address < 0) null else (right as DataFrame<Any?, C, *>).getValueAt(right.getRowKey(address), original)
        } else {
            val address = layout.leftRows.let { if (it == null) row else it[row] }
            val value = if (address < 0) {
                // a row of the right only: its keys those of the right, the other columns of the left null
                val k = leftOn.indexOf(column)
                @Suppress("UNCHECKED_CAST")
                if (k < 0) null else (right as DataFrame<Any?, C, *>).getValueAt(right.getRowKey(layout.rightRows[row]), rightOn[k])
            } else {
                @Suppress("UNCHECKED_CAST")
                (left as DataFrame<Any?, C, *>).getValueAt(left.getRowKey(address), layout.fromLeft[column] ?: column)
            }
            layout.keyClasses[column]?.let { ofExactClass(value, it) } ?: value
        }
    }

    override fun columnSlice(column: C): ColumnSlice? {
        val layout = layout
        if (distanceInto != null && column == distanceInto) return ColumnSlice(layout.distances!!, null)
        val original = layout.fromRight[column]
        if (original != null) return right.columnSlice(original)?.remap(layout.rightRows)
        // the keys of the rows of the right only come from the right: read cell by cell
        if (column in leftOn && (!layout.leftOnly || column in layout.keyClasses)) return null
        return left.columnSlice(layout.fromLeft[column] ?: column)?.let { slice -> layout.leftRows?.let { slice.remap(it) } ?: slice }
    }
}

/** Every row of [left] with every row of [right] ([crossJoin]): row r joins row r / right.rowCount of the left with row r % right.rowCount of the right. */
private class CrossJoinDataFrame<C>(
    private val left: DataFrame<*, C, *>,
    private val right: DataFrame<*, C, *>,
    private val onCollision: (C) -> C,
) : DerivedDataFrame<Int, C, CrossJoinDataFrame.Layout<C>>(listOf(left, right)), SlicedDataFrame<C> {
    /** The number of rows of each side, the columns, and those of the right by their key in the result. */
    class Layout<C>(val n: Int, val m: Int, val columns: UniqueIndex<C>, val fromRight: Map<C, C>) {
        // the addresses of the rows of each side, made when a column is first read at once
        val leftAddresses: IntArray by sharedLazy { IntArray(n * m) { it / m } }
        val rightAddresses: IntArray by sharedLazy { IntArray(n * m) { it % m } }
    }

    override fun computeLayout(): Layout<C> {
        val n = left.rowCount
        val m = right.rowCount
        require(n.toLong() * m <= Int.MAX_VALUE) { "A cross join of $n by $m rows would have more than ${Int.MAX_VALUE}" }
        val keys = left.columns().toMutableList()
        val fromRight = LinkedHashMap<C, C>()
        for (column in right.columns()) {
            val key = if (column in keys) onCollision(column) else column
            require(key !in keys) { "Column $key is in both data frames" }
            keys.add(key)
            fromRight[key] = column
        }
        return Layout(n, m, DefaultUniqueIndex(keys), fromRight)
    }

    override val rowIndex: UniqueIndex<Int> get() = IntegerRangeUniqueIndex(0, layout.n * layout.m - 1)
    override val columnIndex: UniqueIndex<C> get() = layout.columns
    override fun getRowClass(row: Int): KClass<*>? = null

    override fun getColumnClass(column: C): KClass<*> = layout.fromRight[column]?.let { right.getColumnClass(it) } ?: left.getColumnClass(column)

    override fun getColumnName(column: C): String? {
        val original = layout.fromRight[column]
        return when {
            original == null -> left.getColumnName(column)
            original == column -> right.getColumnName(column)
            else -> column?.toString()
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun getValueAt(row: Int, column: C): Any? {
        val layout = layout
        val original = layout.fromRight[column]
        return if (original != null) (right as DataFrame<Any?, C, *>).getValueAt(right.getRowKey(row % layout.m), original)
        else (left as DataFrame<Any?, C, *>).getValueAt(left.getRowKey(row / layout.m), column)
    }

    override fun columnSlice(column: C): ColumnSlice? {
        val layout = layout
        val original = layout.fromRight[column]
        return if (original != null) right.columnSlice(original)?.remap(layout.rightAddresses)
        else left.columnSlice(column)?.remap(layout.leftAddresses)
    }
}

private class CachedDataFrame<R, C>(private val source: DataFrame<R, C, *>) :
    DerivedDataFrame<R, C, ColumnStoreDataFrame<R, C>>(listOf(source)), ColumnarDataFrame<C>, SlicedDataFrame<C> {
    override fun computeLayout(): ColumnStoreDataFrame<R, C> = source.materialize()

    override val holdsValues: Boolean get() = true
    override val sameRows: Boolean get() = true

    override val rowIndex: UniqueIndex<R> get() = layout.rowIndex
    override val columnIndex: UniqueIndex<C> get() = layout.columnIndex
    override fun getRowClass(row: R): KClass<*>? = source.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = layout.getColumnClass(column)
    override fun getColumnName(column: C): String? = layout.getColumnName(column)
    override fun getValueAt(row: R, column: C): Any? = layout.getValueAt(row, column)
    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean = layout.readColumn(column, from, to, into)
    override fun readDoubles(column: C, from: Int, to: Int, into: DoubleArray): Boolean = layout.readDoubles(column, from, to, into)
    override fun columnSlice(column: C): ColumnSlice? = layout.columnSlice(column)
}
