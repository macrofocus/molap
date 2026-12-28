/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.reflect.KClass

/**
 * The values of a column of a data frame by row address (from 0 until [size]), resolved once: the [column] held in
 * memory and, where the rows of the data frame are not those of the column (a filter, a sort, a join), the [addresses]
 * of its rows in it, -1 for a row that has no value there (an unmatched row of a left join).
 *
 * The operations (sum, sortBy, groupBy, distinct, joins…) read the columns of a data frame through it when the data
 * frame can give one ([columnSlice]), without looking up a row key or boxing a number per cell: a [ColumnStoreDataFrame]
 * and the views made of it (select, rename, filter, sortBy, joins, cache…) can.
 *
 * @author Luc Girardin
 */
class ColumnSlice(val column: DataColumn<*>, val addresses: IntArray?) {
    /** The number of rows. */
    val size: Int get() = addresses?.size ?: column.size

    /** The class of the values. */
    val type: KClass<*> get() = column.type

    /** The address in the [column] of the row at [index], -1 if none. */
    fun address(index: Int): Int = if (addresses == null) index else addresses[index]

    /** The value of the row at the [index], null if it has none. */
    operator fun get(index: Int): Any? {
        val a = address(index)
        return if (a < 0) null else column[a]
    }

    /** Whether the row at the [index] has no value. */
    fun isNull(index: Int): Boolean {
        val a = address(index)
        return a < 0 || column.isNull(a)
    }

    /** The rows at the [outer] addresses of this slice (-1: none). */
    fun remap(outer: IntArray): ColumnSlice = ColumnSlice(
        column,
        if (addresses == null) outer else remapInChunks(addresses, outer),
    )

    /**
     * The values as a column of their own (the values copied unless they are all of the [column], in order; many
     * gathered in chunks, in parallel where there are processors).
     */
    fun toDataColumn(): DataColumn<*> = if (addresses == null) column else gatherInChunks(column, addresses) ?: column.slice(addresses)

    /** The values as doubles (NaN for null), false if they are not numbers. */
    fun readDoubles(into: DoubleArray): Boolean {
        val c = column
        val a = addresses
        val n = size
        when (c) {
            is DoubleColumn -> {
                val v = c.values
                val nulls = c.nulls
                if (a == null && nulls == null) convertRows(n) { from, to -> v.copyInto(into, from, from, to) }
                else if (a == null) convertRows(n) { from, to -> for (i in from until to) into[i] = if (nulls!![i]) Double.NaN else v[i] }
                else convertRows(n) { from, to ->
                    for (i in from until to) {
                        val r = a[i]
                        into[i] = if (r < 0 || (nulls != null && nulls[r])) Double.NaN else v[r]
                    }
                }
            }
            is IntColumn -> {
                val v = c.values
                if (a == null && c.nulls == null) convertRows(n) { from, to -> toDoubles(v, from, to, into, from) }
                else convertRows(n) { from, to -> for (i in from until to) { val r = address(i); into[i] = if (r < 0 || c.isNull(r)) Double.NaN else v[r].toDouble() } }
            }
            is LongColumn -> {
                val v = c.values
                if (a == null && c.nulls == null) convertRows(n) { from, to -> toDoubles(v, from, to, into, from) }
                else convertRows(n) { from, to -> for (i in from until to) { val r = address(i); into[i] = if (r < 0 || c.isNull(r)) Double.NaN else v[r].toDouble() } }
            }
            else -> {
                if (c.type !in NUMERIC) return false
                for (i in 0 until size) into[i] = (get(i) as Number?)?.toDouble() ?: Double.NaN
            }
        }
        return true
    }

    override fun toString(): String = "ColumnSlice(${column::class.simpleName}, ${size} rows${if (addresses != null) ", remapped" else ""})"

    companion object {
        @PublishedApi
        internal val NUMERIC: Set<KClass<*>> = setOf(Double::class, Float::class, Long::class, Int::class, Short::class, Byte::class, Number::class)
    }
}

/**
 * Calls [action] with the index and value of every row that holds a number, as a double, in order, without boxing for
 * the columns held unboxed. False (and nothing called) if the values are not numbers.
 */
inline fun ColumnSlice.forEachDouble(action: (index: Int, value: Double) -> Unit): Boolean {
    val c = column
    val a = addresses
    when (c) {
        is DoubleColumn -> {
            val v = c.values
            val nulls = c.nulls
            if (a == null) {
                if (nulls == null) for (i in v.indices) action(i, v[i])
                else for (i in v.indices) if (!nulls[i]) action(i, v[i])
            } else {
                for (i in a.indices) {
                    val r = a[i]
                    if (r >= 0 && (nulls == null || !nulls[r])) action(i, v[r])
                }
            }
        }
        is IntColumn -> {
            val v = c.values
            if (a == null) {
                if (c.nulls == null) for (i in v.indices) action(i, v[i].toDouble())
                else for (i in v.indices) if (!c.isNull(i)) action(i, v[i].toDouble())
            } else {
                for (i in a.indices) { val r = a[i]; if (r >= 0 && !c.isNull(r)) action(i, v[r].toDouble()) }
            }
        }
        is LongColumn -> {
            val v = c.values
            for (i in 0 until size) { val r = address(i); if (r >= 0 && !c.isNull(r)) action(i, v[r].toDouble()) }
        }
        else -> {
            if (c.type !in ColumnSlice.NUMERIC) return false
            for (i in 0 until size) { val value = get(i) as Number?; if (value != null) action(i, value.toDouble()) }
        }
    }
    return true
}

/**
 * A data frame that gives the values of its columns as [ColumnSlice]s.
 *
 * @author Luc Girardin
 */
interface SlicedDataFrame<Column> {
    /** The values of the [column], or null if it cannot give them so (the values are then read cell by cell). */
    fun columnSlice(column: Column): ColumnSlice?
}

/** The values of the [column] by row address, if the data frame can give them without reading cell by cell. */
@Suppress("UNCHECKED_CAST")
fun <C> DataFrame<*, C, *>.columnSlice(column: C): ColumnSlice? = (this as? SlicedDataFrame<C>)?.columnSlice(column)

/**
 * The values of the [column], by row address: from a [ColumnSlice] where the data frame gives one, else read at once
 * ([ColumnarDataFrame]) or cell by cell.
 */
fun <C> DataFrame<*, C, *>.readValues(column: C): Array<Any?> {
    val n = rowCount
    columnSlice(column)?.let { slice -> return Array(n) { slice[it] } }
    val into = arrayOfNulls<Any?>(n)
    @Suppress("UNCHECKED_CAST")
    val columnar = this as? ColumnarDataFrame<C>
    if (columnar != null && columnar.readColumn(column, 0, n, into)) return into
    @Suppress("UNCHECKED_CAST")
    val frame = this as DataFrame<Any?, C, *>
    for (i in 0 until n) into[i] = frame.getValueAt(frame.getRowKey(i), column)
    return into
}

// ---------------------------------------------------------------------------------------------------------------------
// Statistics of a column (after Kotlin DataFrame's sum, mean, min, max, median, std)

/**
 * The count, sum, smallest and largest of the numbers of the [column]: kept with a column held in memory once computed,
 * read at once from the columns of the views made of one, else cell by cell.
 */
private fun <C> DataFrame<*, C, *>.statistics(column: C): NumberStatistics {
    val slice = columnSlice(column)
    if (slice != null) {
        (if (slice.addresses == null) slice.column.statistics else NumberStatistics.of(slice))?.let { return it }
    }
    var count = 0
    var sum = 0.0
    var min = Double.POSITIVE_INFINITY
    var max = Double.NEGATIVE_INFINITY
    var nan = false
    for (value in readValues(column)) {
        if (value !is Number) continue
        val v = value.toDouble()
        count++
        sum += v
        if (v < min) min = v
        if (v > max) max = v
        if (v.isNaN()) nan = true
    }
    return when {
        count == 0 -> NumberStatistics(0, 0.0, null, null)
        nan -> NumberStatistics(count, sum, Double.NaN, Double.NaN)
        else -> NumberStatistics(count, sum, min, max)
    }
}

/** The sum of the numbers of the [column] (nulls and other values ignored), 0 if none. */
fun <C> DataFrame<*, C, *>.sum(column: C): Double {
    columnSlice(column)?.let { slice -> if (slice.addresses == null) slice.column.sum?.let { return it } }
    return statistics(column).sum
}

/** The mean of the numbers of the [column] (nulls and other values ignored), NaN if none. */
fun <C> DataFrame<*, C, *>.mean(column: C): Double = statistics(column).let { if (it.count == 0) Double.NaN else it.sum / it.count }

/** The smallest number of the [column] (nulls and other values ignored), null if none, NaN if one is NaN. */
fun <C> DataFrame<*, C, *>.min(column: C): Double? = statistics(column).min

/** The largest number of the [column] (nulls and other values ignored), null if none, NaN if one is NaN. */
fun <C> DataFrame<*, C, *>.max(column: C): Double? = statistics(column).max

/**
 * The count, sum, smallest and largest of the finite numbers of the [column], NaN, infinities, nulls and other values
 * left out (min and max null if none, as Doubles): the range of an axis, a scale or a color map, which [min] and [max]
 * are not (NaN if a value is). Kept with a column held in memory once computed, read at once from the columns of the
 * views made of one, else in chunks ([readColumnAsDoubles]).
 */
fun <C> DataFrame<*, C, *>.columnStatistics(column: C): ColumnStatistics {
    val statistics = finiteStatistics(column)
    return ColumnStatistics(statistics.min, statistics.max, statistics.sum, statistics.count.toLong())
}

private fun <C> DataFrame<*, C, *>.finiteStatistics(column: C): NumberStatistics {
    val slice = columnSlice(column)
    if (slice != null) {
        (if (slice.addresses == null) slice.column.finiteStatistics else NumberStatistics.finite(slice))?.let { return it }
    }
    // Not held in memory, or not of a class of numbers (a column of objects may hold some): as doubles, the other
    // values as NaN, left out
    val finite = FiniteStatistics()
    val n = rowCount
    val buffer = DoubleArray(minOf(n, 4096))
    var from = 0
    while (from < n) {
        val to = minOf(n, from + buffer.size)
        readColumnAsDoubles(column, from, to, buffer)
        for (i in 0 until to - from) finite.add(buffer[i])
        from = to
    }
    return finite.build()
}

/** The median of the numbers of the [column] (the mean of the two middle ones for an even count), null if none. */
fun <C> DataFrame<*, C, *>.median(column: C): Double? {
    // a column of doubles without nulls nor NaN read where it is, not copied
    val slice = columnSlice(column)
    val c = slice?.column
    if (c is DoubleColumn && slice.addresses == null && c.nulls == null) {
        val n = c.values.size
        val m = n / 2
        // null if a value is NaN
        if (n > 0) ranksWithoutNaN(c.values, 0, n, if (n % 2 == 1) m else m - 1, m)?.let { (low, high) ->
            return if (n % 2 == 1) high else (low + high) / 2
        }
    }
    // selected, not sorted: as the middle of the sorted numbers (NaN last)
    val values = DoubleArray(rowCount)
    val n = numbersInto(column, values)
    return medianOf(values, 0, n)
}

/**
 * The standard deviation of the numbers of the [column], their squared deviations divided by n - [ddof] (of a sample
 * by default: n - 1), NaN for [ddof] numbers or fewer.
 */
fun <C> DataFrame<*, C, *>.std(column: C, ddof: Int = 1): Double = kotlin.math.sqrt(variance(column, ddof))

/** The variance of the numbers of the [column], divided by n - [ddof] (of a sample by default), NaN for [ddof] numbers or fewer. */
fun <C> DataFrame<*, C, *>.variance(column: C, ddof: Int = 1): Double {
    val slice = columnSlice(column)
    val c = slice?.column
    if (c is DoubleColumn && slice.addresses == null && c.nulls == null) {
        // in chunks, each in four lanes ([NumberStatistics.ofDoubles])
        val values = c.values
        val n = values.size
        if (n <= ddof) return Double.NaN
        val chunks = doubleChunks(n)
        val mean = overChunks(n, chunks) { _, from, to -> sumOfLanes(values, from, to) }.sum() / n
        return overChunks(n, chunks) { _, from, to -> squaresOfLanes(values, from, to, mean) }.sum() / (n - ddof)
    }
    if (slice != null && reductionsInBlocks && (c is DoubleColumn || c is IntColumn || c is LongColumn)) {
        // two passes over the numbers, in blocks and lanes as their sum ([NumberStatistics.inBlocks])
        val statistics = NumberStatistics.inBlocks(slice, finiteOnly = false)
        val count = statistics.count
        if (count <= ddof) return Double.NaN
        val mean = statistics.sum / count
        val n = slice.size
        return overChunks(n, doubleChunks(n)) { _, from, to ->
            val buffer = DoubleArray(minOf(NUMBER_BLOCK, to - from))
            var squares = 0.0
            slice.numbersInBlocks(from, to, buffer, finiteOnly = false) { k -> squares += squaresOfLanes(buffer, 0, k, mean) }
            squares
        }.sum() / (count - ddof)
    }
    if (slice != null) {
        // two passes over the column, no copy: the same sums, in the same order
        var count = 0
        var sum = 0.0
        if (slice.forEachDouble { _, v -> sum += v; count++ }) {
            if (count <= ddof) return Double.NaN
            val mean = sum / count
            var squares = 0.0
            slice.forEachDouble { _, v -> squares += (v - mean) * (v - mean) }
            return squares / (count - ddof)
        }
    }
    val values = numbers(column)
    if (values.size <= ddof) return Double.NaN
    val mean = values.average()
    var squares = 0.0
    for (v in values) squares += (v - mean) * (v - mean)
    return squares / (values.size - ddof)
}

/** The numbers of the [column], nulls and other values left out. */
private fun <C> DataFrame<*, C, *>.numbers(column: C): DoubleArray {
    val all = DoubleArray(rowCount)
    val n = numbersInto(column, all)
    return if (n == all.size) all else all.copyOf(n)
}

/** The numbers of the [column] (nulls and other values left out) put first in [into] (of its row count); how many. */
internal fun <C> DataFrame<*, C, *>.numbersInto(column: C, into: DoubleArray): Int {
    val slice = columnSlice(column)
    val c = slice?.column
    if (c is DoubleColumn && slice.addresses == null && c.nulls == null) {
        c.values.copyInto(into)
        return c.values.size
    }
    var n = 0
    if (slice?.forEachDouble { _, v -> into[n++] = v } != true) {
        for (value in readValues(column)) if (value is Number) into[n++] = value.toDouble()
    }
    return n
}

/**
 * [block] over the [n] rows of a column, a loop that only copies or converts them: in this thread for fewer than
 * [CONVERTED_IN_PARALLEL] (0.2 ms for a million), else in parallel. In blocks there too: a JIT compiles a method called
 * for each within the first run, one called once for all the rows only after several.
 */
private fun convertRows(n: Int, block: RowBlock) {
    if (n >= CONVERTED_IN_PARALLEL || ParallelGroups.forced) return overRows(n, doubleChunks(n), block)
    var i = 0
    while (i < n) {
        val next = if (n - i > ROWS_BLOCK) i + ROWS_BLOCK else n
        block.rows(i, next)
        i = next
    }
}

/**
 * [values][from until to] as doubles, into [into] from [at] on. The one loop of all that read a column of ints as
 * numbers (its conversion, the expressions), so that the first use of one finds it compiled by another.
 */
internal fun toDoubles(values: IntArray, from: Int, to: Int, into: DoubleArray, at: Int) {
    for (i in 0 until to - from) into[at + i] = values[from + i].toDouble()
}

/** As the other, for longs. */
internal fun toDoubles(values: LongArray, from: Int, to: Int, into: DoubleArray, at: Int) {
    for (i in 0 until to - from) into[at + i] = values[from + i].toDouble()
}

private const val CONVERTED_IN_PARALLEL = 1 shl 22
