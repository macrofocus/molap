/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass
import org.molap.platform.sharedLazy

/**
 * A data frame of columns held in memory ([DataColumn]s: numbers unboxed, strings in dictionaries). Immutable. Reads
 * whole columns at once ([ColumnarDataFrame]), the numbers as doubles without boxing ([readColumnAsDoubles]).
 *
 * Built by [columnStoreOf], a [ColumnStoreBuilder] (rows numbered from 0), [DataFrame.toColumnStore] (any data frame
 * copied, its rows numbered from 0) or [DataFrame.materialize] (any data frame copied, its row keys kept).
 *
 * @param rowIndex the keys of the rows, in the order of the values of the columns
 * @param names the names of the columns ([getColumnName]) where not their key
 * @author Luc Girardin
 */
class ColumnStoreDataFrame<R, C>(
    override val rowIndex: UniqueIndex<R>,
    columns: List<Pair<C, DataColumn<*>>>,
    private val names: Map<C, String> = emptyMap(),
) : AbstractDataFrame<R, C, Any?>(), ColumnarDataFrame<C>, SlicedDataFrame<C> {
    private val data: List<DataColumn<*>> = columns.map { it.second }

    override val isStill: Boolean get() = true

    override val columnIndex: UniqueIndex<C> = DefaultUniqueIndex(columns.map { it.first }.toMutableList())

    init {
        for ((key, column) in columns) {
            require(column.size == rowIndex.size) { "Column $key has ${column.size} values for ${rowIndex.size} rows" }
        }
        require(columnIndex.size == columns.size) { "Duplicate column keys: ${columns.map { it.first }}" }
    }

    /** The values of the [column], by row address. */
    fun dataColumn(column: C): DataColumn<*> {
        val address = columnIndex.getAddress(column)
        require(address >= 0) { "No column $column" }
        return data[address]
    }

    /** The values of the [column] with their type, by row address. */
    @Suppress("UNCHECKED_CAST")
    fun <T> dataColumn(column: ColumnKey<C, T>): DataColumn<T> = dataColumn(column.key) as DataColumn<T>

    override fun getColumnName(column: C): String? = names[column] ?: column?.toString()

    override fun getRowClass(row: R): KClass<*>? = null

    override fun getColumnClass(column: C): KClass<*> = dataColumn(column).type

    override fun getValueAt(row: R, column: C): Any? {
        val address = rowIndex.getAddress(row)
        require(address >= 0) { "No row $row" }
        return dataColumn(column)[address]
    }

    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean {
        val address = columnIndex.getAddress(column)
        if (address < 0) return false
        data[address].copyInto(from, to, into)
        return true
    }

    override fun readDoubles(column: C, from: Int, to: Int, into: DoubleArray): Boolean {
        val address = columnIndex.getAddress(column)
        return address >= 0 && data[address].copyDoubles(from, to, into)
    }

    override fun columnSlice(column: C): ColumnSlice? {
        val address = columnIndex.getAddress(column)
        return if (address < 0) null else ColumnSlice(data[address], null)
    }

    /** The rows at the [addresses], in their order, as a new column store (the values copied, the row keys kept). */
    fun sliceRows(addresses: IntArray): ColumnStoreDataFrame<R, C> =
        ColumnStoreDataFrame(rowIndex.keepAddresses(addresses), columns().map { it to dataColumn(it).slice(addresses) }, names)

    /** The names of the columns that are not their key. */
    internal fun columnNames(): Map<C, String> = names

    /** Whether the rows are numbered from 0 (the row keys are their addresses). */
    internal val numbered: Boolean
        get() = rowIndex is IntegerRangeUniqueIndex && (rowCount == 0 || rowIndex.getKey(0) == 0)

    companion object
}

/** A column store of the [columns], in order, its rows numbered from 0. */
fun <C> columnStoreOf(vararg columns: Pair<C, DataColumn<*>>): ColumnStoreDataFrame<Int, C> =
    ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, (columns.firstOrNull()?.second?.size ?: 0) - 1), columns.asList())

/**
 * A copy of the data frame in memory, detached from it: its row keys, column keys, names and classes
 * ([DataFrame.getColumnClass]) kept, its values read now, at once where it can ([ColumnarDataFrame]). A view
 * (filter, join, added column…) is so computed once, its values then read without going through the data frames it is
 * made of; it no longer follows their changes (see [cache] for a copy that does).
 *
 * A value not of the class of its column (a source that declares a column of String holding numbers) is kept as it
 * is: the column is then held boxed.
 */
fun <R, C> DataFrame<R, C, *>.materialize(): ColumnStoreDataFrame<R, C> {
    if (this is ColumnStoreDataFrame<*, *>) {
        @Suppress("UNCHECKED_CAST")
        return this as ColumnStoreDataFrame<R, C>
    }
    val rows: UniqueIndex<R> = rowIndex.let { index ->
        // the indexes of the integer ranges are immutable; any other copied, whatever holds it
        if (index is IntegerRangeUniqueIndex) index else DefaultUniqueIndex(rows().toMutableList())
    }
    val (columns, names) = readColumns()
    return ColumnStoreDataFrame(rows, columns, names)
}

/**
 * A copy of the data frame in memory, as [materialize], but its rows numbered from 0 (their keys dropped, as in Kotlin
 * DataFrame).
 */
fun <C> DataFrame<*, C, *>.toColumnStore(): ColumnStoreDataFrame<Int, C> {
    if (this is ColumnStoreDataFrame<*, *> && numbered) {
        @Suppress("UNCHECKED_CAST")
        return this as ColumnStoreDataFrame<Int, C>
    }
    val (columns, names) = readColumns()
    return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, rowCount - 1), columns, names)
}

/** The values of every column, by row address, and the names of the columns that are not their key. */
private fun <C> DataFrame<*, C, *>.readColumns(): Pair<List<Pair<C, DataColumn<*>>>, Map<C, String>> {
    val n = rowCount
    @Suppress("UNCHECKED_CAST")
    val columnar = this as? ColumnarDataFrame<C>
    @Suppress("UNCHECKED_CAST")
    val frame = this as DataFrame<Any?, C, *>
    // the row keys, looked up once for the columns read cell by cell
    val rows: List<Any?> by sharedLazy { (0 until n).map { frame.getRowKey(it) } }
    val buffer = arrayOfNulls<Any?>(minOf(n, 8192))
    val names = LinkedHashMap<C, String>()
    val keys = columns().toList()
    // the values of the columns held in memory, gathered unboxed: the slices found here (a view may compute its layout
    // now), then gathered in parallel on the JVM when there are many rows (reads at random addresses, bound by memory)
    val slices = keys.map { column -> columnSlice(column)?.takeIf { it.type == getColumnClass(column) } }
    // on Kotlin/Native the columns of numbers or codes gathered in chunks by all the threads at once (one call: each costs
    // the waking of its threads), the others a column per thread (on the JVM each in chunks within: parallel calls nest)
    val gathered = arrayOfNulls<DataColumn<*>>(slices.size)
    val chunked = ArrayList<Int>()
    val others = ArrayList<Int>()
    for (c in slices.indices) {
        val slice = slices[c] ?: continue
        if (columnsGatheredAtOnce && slice.addresses != null && gathersInChunks(slice.column, n)) chunked.add(c) else others.add(c)
    }
    if (chunked.isNotEmpty()) gatherColumnsInChunks(chunked.map { slices[it]!! }, n).forEachIndexed { k, column -> gathered[chunked[k]] = column }
    val rest = if (n >= 1 shl 16 && others.size > 1) others.mapInParallel { slices[it]!!.toDataColumn() } else others.map { slices[it]!!.toDataColumn() }
    others.forEachIndexed { k, c -> gathered[c] = rest[k] }
    val columns = keys.mapIndexed { c, column ->
        getColumnName(column)?.let { if (it != column.toString()) names[column] = it }
        gathered[c]?.let { return@mapIndexed column to it }
        val builder = DataColumnBuilder(getColumnClass(column), n, lenient = true)
        var from = 0
        while (from < n) {
            val to = minOf(n, from + buffer.size)
            if (columnar != null && columnar.readColumn(column, from, to, buffer)) {
                for (i in 0 until to - from) builder.add(buffer[i])
            } else {
                for (i in from until to) builder.add(frame.getValueAt(rows[i], column))
            }
            from = to
        }
        column to builder.build()
    }
    return columns to names
}

/**
 * Reads the values of the [column] at the rows [from] until [to] (their addresses) into [into] as doubles, null and
 * non-numbers as NaN: at once from a [ColumnarDataFrame] that can, else cell by cell.
 */
fun <C> DataFrame<*, C, *>.readColumnAsDoubles(column: C, from: Int, to: Int, into: DoubleArray) {
    @Suppress("UNCHECKED_CAST")
    val columnar = this as? ColumnarDataFrame<C>
    if (columnar != null && columnar.readDoubles(column, from, to, into)) return
    val buffer = arrayOfNulls<Any?>(to - from)
    if (columnar != null && columnar.readColumn(column, from, to, buffer)) {
        for (i in buffer.indices) into[i] = (buffer[i] as? Number)?.toDouble() ?: Double.NaN
        return
    }
    for (i in from until to) into[i - from] = (getValueAt(getRowKey(i), column) as? Number)?.toDouble() ?: Double.NaN
}

/**
 * Builds a [ColumnStoreDataFrame] row by row, its rows numbered from 0:
 * ```
 * val df = ColumnStoreBuilder("name" to String::class, "price" to Double::class)
 *     .addRow("a", 1.0).addRow("b", null).build()
 * ```
 *
 * @author Luc Girardin
 */
class ColumnStoreBuilder<C>(vararg columns: Pair<C, KClass<*>>) {
    private val keys = columns.map { it.first }
    private val builders = columns.map { DataColumnBuilder(it.second) }

    /** Adds a row with these [values], one for each column. */
    fun addRow(vararg values: Any?): ColumnStoreBuilder<C> {
        require(values.size == builders.size) { "${values.size} values for ${builders.size} columns" }
        for (i in values.indices) builders[i].add(values[i])
        return this
    }

    /** The data frame of the rows added, numbered from 0. */
    fun build(): ColumnStoreDataFrame<Int, C> {
        val columns = keys.zip(builders.map { it.build() })
        return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, (builders.firstOrNull()?.count ?: 0) - 1), columns)
    }
}
