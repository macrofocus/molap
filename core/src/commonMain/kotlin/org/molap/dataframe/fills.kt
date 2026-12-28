/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.collection.UniversalComparator
import kotlinx.datetime.TimeZone
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/*
 * Missing values filled by a strategy, after Polars' fill_null(strategy=...) and interpolate: df.fillNulls("price")
 * .forward(), .backward(limit = 2), .withMean(), .withMin(), .withMax(); df.interpolate("price"). Each a view: the
 * columns computed whole when first read (the values gathered from the column, which keeps its class, a dictionary
 * included), again after any change of the data frame.
 */

/**
 * Which cells an [Update] chooses when it reads their value only: tested on the column without boxing.
 *
 * @author Luc Girardin
 */
internal enum class Missing { NULL, NAN, NA }

/** 0 of the class [type] (0.0 for Double, 0L for Long…), or of the class of [value] in a column of another class. */
internal fun zeroOf(type: KClass<*>, value: Any?): Any = when (type) {
    Double::class -> 0.0
    Float::class -> 0f
    Long::class -> 0L
    Int::class -> 0
    Short::class -> 0.toShort()
    Byte::class -> 0.toByte()
    else -> when (value) {
        is Double -> 0.0
        is Float -> 0f
        is Long -> 0L
        else -> 0
    }
}

/**
 * The cells chosen replaced by the last value before them in their column that is not chosen, at most [limit] cells
 * in a row (all if null), as Polars' `fill_null(strategy="forward", limit)`: those before any value kept as they are.
 * The column keeps its class (its values gathered, a dictionary of strings kept).
 */
fun <R, C, V> Update<R, C, V>.forward(limit: Int? = null): DataFrame<R, C, Any?> = filled(FillStrategy.FORWARD, limit)

/** The cells chosen replaced by the next value after them that is not chosen, at most [limit] in a row (see [forward]). */
fun <R, C, V> Update<R, C, V>.backward(limit: Int? = null): DataFrame<R, C, Any?> = filled(FillStrategy.BACKWARD, limit)

/**
 * The cells chosen replaced by the mean of the numbers of their column that are not chosen, as Polars'
 * `fill_null(strategy="mean")`: a column of integers keeps its class, the mean truncated toward zero as Polars does;
 * left as they are if the column has no number.
 */
fun <R, C, V> Update<R, C, V>.withMean(): DataFrame<R, C, Any?> = filled(FillStrategy.MEAN, null)

/** The cells chosen replaced by the median of the numbers of their column that are not chosen (truncated for integers). */
fun <R, C, V> Update<R, C, V>.withMedian(): DataFrame<R, C, Any?> = filled(FillStrategy.MEDIAN, null)

/** The cells chosen replaced by the smallest value of their column that is not chosen (numbers, or values compared as by sortBy). */
fun <R, C, V> Update<R, C, V>.withMin(): DataFrame<R, C, Any?> = filled(FillStrategy.MIN, null)

/** The cells chosen replaced by the largest value of their column that is not chosen (numbers, or values compared as by sortBy). */
fun <R, C, V> Update<R, C, V>.withMax(): DataFrame<R, C, Any?> = filled(FillStrategy.MAX, null)

/**
 * What missing values are replaced by: the value before or after them, or a statistic of the column.
 *
 * @author Luc Girardin
 */
internal enum class FillStrategy { FORWARD, BACKWARD, MEAN, MEDIAN, MIN, MAX }

private fun <R, C, V> Update<R, C, V>.filled(strategy: FillStrategy, limit: Int?): DataFrame<R, C, Any?> {
    require(limit == null || limit >= 0) { "A limit is not negative: $limit" }
    val columns = columns
    val missing = missing
    val predicate = predicate
    return FilledDataFrame(dataFrame, columns) { df, column ->
        val chosen = df.chosenCells(column, missing, predicate)
        when (strategy) {
            FillStrategy.FORWARD, FillStrategy.BACKWARD -> gathered(df, column, chosen, null, limit, strategy == FillStrategy.BACKWARD)
            else -> withStatistic(df, column, chosen, strategy)
        }
    }
}

/** Which cells of the [column] are chosen: by [missing] where it says, without boxing, else by the [predicate]. */
internal fun <R, C> DataFrame<R, C, *>.chosenCells(column: C, missing: Missing?, predicate: ((DataRow<R, C>, Any?) -> Boolean)?): BooleanArray {
    val n = rowCount
    val slice = columnSlice(column)
    if (missing != null && slice != null) {
        val c = slice.column
        if (c is DoubleColumn) {
            return BooleanArray(n) { i ->
                val a = slice.address(i)
                val isNull = a < 0 || c.isNull(a)
                when (missing) {
                    Missing.NULL -> isNull
                    Missing.NAN -> !isNull && c.values[a].isNaN()
                    Missing.NA -> isNull || c.values[a].isNaN()
                }
            }
        }
        if (c is IntColumn || c is LongColumn || c is BooleanColumn || c is DictionaryColumn<*>) {
            return if (missing == Missing.NAN) BooleanArray(n) else BooleanArray(n) { slice.isNull(it) }
        }
    }
    val values = readValues(column)
    if (missing != null || predicate == null) {
        return BooleanArray(n) { i ->
            val v = values[i]
            val nan = (v is Double && v.isNaN()) || (v is Float && v.isNaN())
            when (missing) {
                Missing.NAN -> nan
                Missing.NA -> v == null || nan
                else -> v == null
            }
        }
    }
    val reader = RowReader(this)
    return BooleanArray(n) { predicate(DataRow(this, DataRow.NO_KEY, it, reader), values[it]) }
}

/** The values of the [column] as a column of its own, by row address (its class kept). */
private fun <C> DataFrame<*, C, *>.wholeColumn(column: C): ColumnSlice =
    columnSlice(column) ?: ColumnSlice(DataColumnBuilder(getColumnClass(column), rowCount, lenient = true).addAll(readValues(column).asList()).build(), null)

/**
 * The [column] with its [chosen] cells replaced by the last value before them (the next after them if [backward]) that
 * is not chosen, within the [runs] (the groups of rows, in their order; all the rows if null), at most [limit] in a row.
 */
internal fun <C> gathered(df: DataFrame<*, C, *>, column: C, chosen: BooleanArray, runs: Runs?, limit: Int?, backward: Boolean): DataColumn<*> {
    val n = chosen.size
    val take = ownRows(n)
    fun fill(rows: IntArray?, from: Int, to: Int) {
        var last = -1
        var run = 0
        var p = if (backward) to - 1 else from
        while (if (backward) p >= from else p < to) {
            val i = rows?.get(p) ?: p
            if (!chosen[i]) {
                last = i
                run = 0
            } else {
                run++
                if (last >= 0 && (limit == null || run <= limit)) take[i] = last
            }
            if (backward) p-- else p++
        }
    }
    if (runs == null) fill(null, 0, n) else for (g in 0 until runs.offsets.size - 1) fill(runs.rows, runs.offsets[g], runs.offsets[g + 1])
    return df.wholeColumn(column).remap(take).toDataColumn()
}

/** The [column] with its [chosen] cells replaced by a statistic of the others ([strategy]): of their class. */
private fun <C> withStatistic(df: DataFrame<*, C, *>, column: C, chosen: BooleanArray, strategy: FillStrategy): DataColumn<*> {
    val base = df.wholeColumn(column).toDataColumn()
    val n = base.size
    val numeric = base.type in ColumnSlice.NUMERIC
    val replacement: Any? = if (numeric) {
        val numbers = DoubleArrayList(n)
        val (values, nulls) = df.doublesOf(column)
        for (i in 0 until n) if (!chosen[i] && (nulls == null || !nulls[i])) numbers.add(values[i])
        val all = numbers.toDoubleArray()
        if (all.isEmpty()) null else when (strategy) {
            FillStrategy.MEAN -> all.average()
            FillStrategy.MEDIAN -> { all.sort(); quantileOfSorted(all, 0, all.size, 0.5, Interpolation.LINEAR) }
            FillStrategy.MIN -> all.min()
            else -> all.max()
        }
    } else {
        require(strategy == FillStrategy.MIN || strategy == FillStrategy.MAX) { "The column $column holds no numbers to fill with a $strategy" }
        val comparator = UniversalComparator()
        var best: Any? = null
        for (i in 0 until n) {
            if (chosen[i]) continue
            val v = base[i] ?: continue
            if (v is Number && v.toDouble().isNaN()) continue
            if (best == null || comparator.compare(v, best).let { if (strategy == FillStrategy.MIN) it < 0 else it > 0 }) best = v
        }
        best
    }
    if (replacement == null) return base
    return when (base) {
        is DoubleColumn -> {
            val r = replacement as Double
            DoubleColumn(DoubleArray(n) { if (chosen[it]) r else base.values[it] }, NullMask.of(n) { !chosen[it] && base.isNull(it) })
        }
        is IntColumn -> {
            val r = (replacement as Double).toInt()
            IntColumn(IntArray(n) { if (chosen[it]) r else base.values[it] }, NullMask.of(n) { !chosen[it] && base.isNull(it) })
        }
        is LongColumn -> {
            val r = (replacement as Double).toLong()
            LongColumn(LongArray(n) { if (chosen[it]) r else base.values[it] }, NullMask.of(n) { !chosen[it] && base.isNull(it) })
        }
        else -> {
            val r = if (numeric && replacement is Double) convertValue(replacement, base.type, column) else replacement
            DataColumnBuilder(base.type, n, lenient = true).apply { for (i in 0 until n) add(if (chosen[i]) r else base[i]) }.build()
        }
    }
}

/** The columns [columns] of the [source] replaced by those [fill] computes, whole, again after any change. */
private class FilledDataFrame<R, C>(
    private val source: DataFrame<R, C, *>,
    private val columns: List<C>,
    private val fill: (DataFrame<R, C, *>, C) -> DataColumn<*>,
) : DerivedDataFrame<R, C, Map<C, DataColumn<*>>>(listOf(source)), SlicedDataFrame<C> {
    init {
        for (column in columns) require(source.columnIndex.contains(column)) { "No column $column" }
    }

    override val holdsValues: Boolean get() = true
    override val sameRows: Boolean get() = true

    override fun computeLayout(): Map<C, DataColumn<*>> = columns.associateWith { fill(source, it) }

    override val rowIndex: UniqueIndex<R> get() = source.rowIndex
    override val columnIndex: UniqueIndex<C> get() = source.columnIndex
    override fun getRowClass(row: R): KClass<*>? = source.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = source.getColumnClass(column)
    override fun getColumnName(column: C): String? = source.getColumnName(column)

    override fun getValueAt(row: R, column: C): Any? {
        if (column !in columns) return source.getValueAt(row, column)
        val address = source.getRowAddress(row)
        return if (address < 0) null else layout.getValue(column)[address]
    }

    override fun columnSlice(column: C): ColumnSlice? = if (column in columns) ColumnSlice(layout.getValue(column), null) else source.columnSlice(column)
}

/** The nulls of the [column] filled forward or [backward] within the groups of the [keys], into a column [into]. */
internal fun <R, C> filledAlong(df: DataFrame<R, C, *>, keys: List<C>, column: C, into: C, limit: Int?, backward: Boolean): DataFrame<R, C, Any?> {
    require(df.columnIndex.contains(column)) { "No column $column" }
    require(limit == null || limit >= 0) { "A limit is not negative: $limit" }
    return df.withComputedColumn(into, df.getColumnClass(column)) { d ->
        gathered(d, column, d.chosenCells(column, Missing.NULL, null), runs(d.groups(keys)), limit, backward)
    }
}

/**
 * A column [into] (the [column] itself by default) added or replaced with the numbers of the [column], its nulls
 * interpolated linearly between the numbers before and after them, as Polars' `interpolate`: by their positions, or
 * by the values of the column [by] if given (numbers, or times: LocalDate, LocalDateTime, Instant, DateTimeTz), the
 * rows taken in the order of those values whatever their order, as Polars' `interpolate_by`. A Double; the nulls
 * before the first number and after the last stay null, as do the rows with no value of [by].
 */
fun <R, C> DataFrame<R, C, *>.interpolate(column: C, into: C = column, by: C? = null): DataFrame<R, C, Any?> =
    interpolated(this, emptyList(), column, into, by)

/** [DataFrame.interpolate] within each group (see [Over.interpolate]). */
fun <C> GroupBy<C>.interpolate(column: C, into: C = column, by: C? = null): DataFrame<*, C, Any?> =
    interpolated(dataFrame, keys, column, into, by)

internal fun <R, C> interpolated(df: DataFrame<R, C, *>, keys: List<C>, column: C, into: C, by: C?): DataFrame<R, C, Any?> {
    require(df.columnIndex.contains(column)) { "No column $column" }
    by?.let { require(df.columnIndex.contains(it)) { "No column $it" } }
    return df.withComputedColumn(into, Double::class) { d ->
        val (y, ynulls) = d.doublesOf(column)
        val n = y.size
        val result = y.copyOf()
        val missing = ynulls?.copyOf() ?: BooleanArray(n)
        val x = by?.let { d.axisOf(it) }
        // the rows of each group in the order to interpolate along: theirs, or that of the values of by
        val order: IntArray
        val bounds: IntArray
        val groups = d.groups(keys)
        val sorted = if (by != null) d.sortedAddresses(listOf(by), listOf(false), listOf(false)) else ownRows(n)
        if (keys.isEmpty()) {
            order = sorted
            bounds = intArrayOf(0, n)
        } else {
            bounds = IntArray(groups.count + 1)
            for (g in groups.codes) bounds[g + 1]++
            for (g in 1..groups.count) bounds[g] += bounds[g - 1]
            val fill = bounds.copyOf()
            order = IntArray(n)
            for (a in sorted) order[fill[groups.codes[a]]++] = a
        }
        for (g in 0 until bounds.size - 1) {
            var previous = -1 // the position in order of the last row with a number
            for (p in bounds[g] until bounds[g + 1]) {
                val i = order[p]
                if (x != null && x.second?.get(i) == true) continue // no position
                if (ynulls != null && ynulls[i]) continue
                if (previous >= 0 && p > previous + 1) {
                    val a = order[previous]
                    for (q in previous + 1 until p) {
                        val r = order[q]
                        if (x != null && x.second?.get(r) == true) continue
                        val t = if (x == null) (q - previous).toDouble() / (p - previous) else (x.first[r] - x.first[a]) / (x.first[i] - x.first[a])
                        result[r] = y[a] + (y[i] - y[a]) * t
                        missing[r] = false
                    }
                }
                previous = p
            }
        }
        DoubleColumn(result, flagMask(missing))
    }
}

/**
 * The values of the [column] as positions on an axis: numbers as doubles, times (LocalDate, LocalDateTime, Instant,
 * DateTimeTz) as milliseconds since the epoch (dates and times without a time zone in UTC); and where there is none.
 */
internal fun <C> DataFrame<*, C, *>.axisOf(column: C): Pair<DoubleArray, BooleanArray?> {
    if (getColumnClass(column) in ColumnSlice.NUMERIC) return doublesOf(column)
    val values = readValues(column)
    var nulls: BooleanArray? = null
    val positions = DoubleArray(values.size) { i ->
        val t = timeMillis(values[i], TimeZone.UTC)
        if (t == null) { (nulls ?: BooleanArray(values.size).also { nulls = it })[i] = true; Double.NaN } else t.toDouble()
    }
    return positions to nulls
}
