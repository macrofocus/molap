/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import org.molap.datetime.DateTimeTz
import org.molap.index.IntegerRangeUniqueIndex
import kotlin.time.Duration
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/*
 * Windows of time, after Polars: rolling(on, period) (a window of a duration ending at each row), groupByDynamic (rows
 * in windows of a frequency, overlapping if their period is longer) and upsample (a row at every step of a frequency).
 * The times of a column (LocalDate, LocalDateTime, Instant, DateTimeTz) are compared as milliseconds, the dates and
 * times without a time zone in UTC; the bins of the frequencies are those of resample (Frequency).
 */

/**
 * Which bounds of a window of time hold the times on them: as Polars' `closed`.
 *
 * @author Luc Girardin
 */
enum class Closed { LEFT, RIGHT, BOTH, NONE }

/**
 * Which time labels a window of [groupByDynamic]: its start, its end, or its first time (as Polars' `label`).
 *
 * @author Luc Girardin
 */
enum class WindowLabel { LEFT, RIGHT, DATAPOINT }

/** The milliseconds since the epoch of a time (a date or a time without a time zone as in UTC), null if none. */
internal fun timeMillis(value: Any?, timeZone: TimeZone): Long? = when (value) {
    null -> null
    is Instant -> value.toEpochMilliseconds()
    is DateTimeTz -> value.datetime.toEpochMilliseconds()
    is LocalDateTime -> value.toInstant(TimeZone.UTC).toEpochMilliseconds()
    is LocalDate -> value.toEpochDays() * 86_400_000L
    else -> throw IllegalArgumentException("Not a time: $value (${value::class.simpleName})")
}

/**
 * Statistics of the numbers of a column over a window of time of the [period] at each row, as Polars' `rolling(on,
 * period, offset, closed)` and `rolling_*_by`: the rows whose time t' is in (t + [offset], t + [offset] + [period]]
 * for the row of time t (the [offset] -[period] by default: the period up to t, the rows of the same time included),
 * its bounds as [closed] says. The data frame need not be sorted by [on]; a row without a time gets null, as does a
 * window with fewer than [minPeriods] numbers. `df.rolling("date", 7.days).mean("sales", into = "week")`.
 */
fun <R, C> DataFrame<R, C, *>.rolling(on: C, period: Duration, closed: Closed = Closed.RIGHT, offset: Duration = -period, minPeriods: Int = 1): TimeRolling<R, C> =
    TimeRolling(this, emptyList(), on, period, closed, offset, minPeriods)

/** [DataFrame.rolling] by time within each group (as Polars' `rolling(…, group_by)`). */
fun <C> GroupBy<C>.rolling(on: C, period: Duration, closed: Closed = Closed.RIGHT, offset: Duration = -period, minPeriods: Int = 1): TimeRolling<*, C> =
    TimeRolling(dataFrame, keys, on, period, closed, offset, minPeriods)

/**
 * The statistics of a window of time ([DataFrame.rolling] by a duration), each a Double column [into] (the column
 * itself by default) computed when first read and again after any change of the data frame.
 *
 * @author Luc Girardin
 */
class TimeRolling<R, C> internal constructor(
    private val dataFrame: DataFrame<R, C, *>,
    private val keys: List<C>,
    val on: C,
    val period: Duration,
    val closed: Closed,
    val offset: Duration,
    val minPeriods: Int,
) {
    init {
        require(dataFrame.columnIndex.contains(on)) { "No column $on" }
        require(dataFrame.getColumnClass(on) in Resample.TIME_CLASSES) { "The column $on holds ${dataFrame.getColumnClass(on).simpleName}, not times" }
        require(!period.isNegative()) { "A period is not negative: $period" }
        require(minPeriods >= 0) { "minPeriods is not negative: $minPeriods" }
        for (key in keys) require(dataFrame.columnIndex.contains(key)) { "No column $key" }
    }

    /** The sum of the numbers in the window. */
    fun sum(column: C, into: C = column): DataFrame<R, C, Any?> = statistic(column, into) { SumWindow(mean = false) }
    /** The mean of the numbers in the window. */
    fun mean(column: C, into: C = column): DataFrame<R, C, Any?> = statistic(column, into) { SumWindow(mean = true) }
    /** The least number in the window. */
    fun min(column: C, into: C = column): DataFrame<R, C, Any?> = statistic(column, into) { ExtremeWindow(it, max = false) }
    /** The greatest number in the window. */
    fun max(column: C, into: C = column): DataFrame<R, C, Any?> = statistic(column, into) { ExtremeWindow(it, max = true) }

    /** The variance of the numbers in the window, of a sample ([ddof] 1) by default. */
    fun variance(column: C, into: C = column, ddof: Int = 1): DataFrame<R, C, Any?> = statistic(column, into) { VarianceWindow(ddof, root = false) }

    /** The standard deviation of the numbers in the window, of a sample ([ddof] 1) by default. */
    fun std(column: C, into: C = column, ddof: Int = 1): DataFrame<R, C, Any?> = statistic(column, into) { VarianceWindow(ddof, root = true) }

    /** The median of the numbers in the window. */
    fun median(column: C, into: C = column): DataFrame<R, C, Any?> = quantile(column, 0.5, into)

    /** The [quantile] (from 0 to 1) of the numbers in the window, interpolated linearly. */
    fun quantile(column: C, quantile: Double, into: C = column): DataFrame<R, C, Any?> {
        require(quantile in 0.0..1.0) { "quantile must be from 0 to 1: $quantile" }
        return statistic(column, into) { QuantileWindow(it, quantile) }
    }

    /** The number of numbers in the window (null only where it has fewer than [minPeriods] rows). */
    fun count(column: C, into: C = column): DataFrame<R, C, Any?> = statistic(column, into, byRows = true) { SumWindow(mean = false) }

    private fun statistic(column: C, into: C, byRows: Boolean = false, state: (capacity: Int) -> WindowState): DataFrame<R, C, Any?> {
        require(dataFrame.columnIndex.contains(column)) { "No column $column" }
        val on = on
        val keys = keys
        val offset = offset.inWholeMilliseconds
        val period = period.inWholeMilliseconds
        val leftClosed = closed == Closed.LEFT || closed == Closed.BOTH
        val rightClosed = closed == Closed.RIGHT || closed == Closed.BOTH
        val minPeriods = minPeriods
        return dataFrame.withComputedColumn(into, Double::class) { df ->
            val (values, _) = df.doublesOf(column, share = true)
            val times = TimesOf(df, on, keys)
            val result = DoubleArray(values.size)
            // the rows without a time have no window
            for (g in 0 until times.groupCount) for (p in times.timed[g] until times.bounds[g + 1]) result[times.order[p]] = Double.NaN
            overGroups(times.bounds) { groupsFrom, groupsTo ->
                val s = state(maxOf(1, times.largestGroup))
                val windows = TimeWindows(values, times.order, times.ms, result, offset, period, leftClosed, rightClosed, minPeriods, byRows, s)
                for (g in groupsFrom until groupsTo) {
                    val start = times.bounds[g]
                    val end = times.timed[g]
                    windows.start(start, end)
                    inBlocks(start, end, ROWS_BLOCK, windows, s)
                }
            }
            DoubleColumn(result, nanMask(result))
        }
    }
}

/**
 * The windows of time of the rows of a group, those of a block after those of the block before it: the statistic of
 * [state] of each put into [result], NaN with fewer than [minPeriods] numbers (or rows, if [byRows], the statistic then
 * the count).
 */
private class TimeWindows(
    private val values: DoubleArray, private val order: IntArray, private val ms: LongArray, private val result: DoubleArray,
    private val offset: Long, private val period: Long, private val leftClosed: Boolean, private val rightClosed: Boolean,
    private val minPeriods: Int, private val byRows: Boolean, private val state: WindowState,
) : RowBlock {
    private var end = 0
    private var lo = 0
    private var hi = 0
    private var added = 0
    private var removed = 0

    /** The next group: its rows with a time at the positions from [first] until [end]. */
    fun start(first: Int, end: Int) {
        this.end = end
        lo = first
        hi = first
        added = first
        removed = first
        state.reset()
    }

    override fun rows(from: Int, to: Int) {
        val values = values
        val order = order
        val ms = ms
        val result = result
        val s = state
        val end = end
        var lo = lo
        var hi = hi
        var added = added
        var removed = removed
        for (p in from until to) {
            val lower = ms[p] + offset
            val upper = lower + period
            while (lo < end && (ms[lo] < lower || (!leftClosed && ms[lo] == lower))) lo++
            if (hi < lo) hi = lo
            while (hi < end && (ms[hi] < upper || (rightClosed && ms[hi] == upper))) hi++
            // out before in: the state holds the rows of [removed, added) only
            while (removed < lo) {
                if (removed < added) { val v = values[order[removed]]; if (!v.isNaN()) s.remove(removed, v) }
                removed++
            }
            if (added < removed) added = removed
            while (added < hi) { val v = values[order[added]]; if (!v.isNaN()) s.add(added, v); added++ }
            val size = maxOf(0, hi - lo)
            result[order[p]] = if ((if (byRows) size else s.count) < minPeriods) Double.NaN else if (byRows) s.count.toDouble() else s.value()
        }
        this.lo = lo
        this.hi = hi
        this.added = added
        this.removed = removed
    }
}

/**
 * The times of the column [on] of [df] as milliseconds (as those of a time zone, in UTC, if [local]), the rows ordered by group of the [keys] (in the order the
 * groups first appear) and by time within each: [order] the addresses, group g from [bounds] g until [bounds] g + 1,
 * its rows with a time until [timed] g (those without one after), [ms] the time of the row at each position.
 *
 * @author Luc Girardin
 */
internal class TimesOf<C>(df: DataFrame<*, C, *>, on: C, keys: List<C>, local: TimeOf? = null) {
    val order: IntArray
    val bounds: IntArray
    val timed: IntArray
    val ms: LongArray
    val groupCount: Int
    val largestGroup: Int

    init {
        // the times read where they are (no copy of them), in chunks
        val n = df.rowCount
        val slice = df.columnSlice(on)
        val raw = if (slice == null) df.readValues(on) else null
        val millis = LongArray(n)
        val none = BooleanArray(n)
        val chunks = joinChunks(n)
        // per chunk: whether a row has no time, whether the times are out of order within it, its first and last time
        val chunkOrder = overBlocks(n, chunks) { _, from, to ->
            val order = ChunkOrder()
            inBlocks(from, to) { a, b ->
                var ordered = true
                var last = order.last
                for (i in a until b) {
                    val v = if (slice != null) slice[i] else raw!![i]
                    val t = if (local == null) timeMillis(v, TimeZone.UTC) else local.local(v)?.let { utcMillis(it) }
                    if (t == null) { none[i] = true; order.missing = true; continue }
                    millis[i] = t
                    if (t < last) ordered = false
                    last = t
                }
                order.last = last
                if (!ordered) order.ordered = false
            }
            // (first and last only read when no row of the chunk lacks a time)
            if (to > from) order.first = millis[from]
            order
        }
        // in order already (as series of times mostly are): no sort
        var inOrder = chunkOrder.none { it.missing || !it.ordered }
        if (inOrder) for (c in 1 until chunkOrder.size) if (chunkOrder[c].first < chunkOrder[c - 1].last) inOrder = false
        val groups = df.groups(keys)
        groupCount = groups.count
        if (inOrder) {
            val runs = runs(groups)
            order = runs.rows
            bounds = runs.offsets
            timed = bounds.copyOfRange(1, groupCount + 1)
        } else {
            // by time (a radix sort, stable), the rows without one last, then by group (a counting sort, stable)
            val withoutTime = IntArrayList()
            val withTime = IntArrayList(n)
            for (i in 0 until n) if (none[i]) withoutTime.add(i) else withTime.add(i)
            val sorted = withTime.toIntArray()
            radixSort(sorted, LongArray(sorted.size) { millis[sorted[it]] xor Long.MIN_VALUE })
            bounds = IntArray(groupCount + 1)
            for (g in groups.codes) bounds[g + 1]++
            for (g in 1..groupCount) bounds[g] += bounds[g - 1]
            val fill = bounds.copyOf()
            order = IntArray(n)
            for (a in sorted) order[fill[groups.codes[a]]++] = a
            timed = fill.copyOf(groupCount)
            for (k in 0 until withoutTime.size) { val a = withoutTime[k]; order[fill[groups.codes[a]]++] = a }
        }
        val rows = order
        val times = LongArray(n)
        overRows(n, chunks) { from, to -> for (p in from until to) times[p] = millis[rows[p]] }
        ms = times
        var largest = 0
        for (g in 0 until groupCount) largest = maxOf(largest, bounds[g + 1] - bounds[g])
        largestGroup = largest
    }
}

/** Of a chunk of [TimesOf]: whether a row has no time, whether its times are in order, its first and last time. */
private class ChunkOrder {
    var missing = false
    var ordered = true
    var first = Long.MIN_VALUE
    var last = Long.MIN_VALUE
}

/** The time [t] (UTC) [times] steps of the frequency [f] later, by the calendar for days, weeks, months, quarters and years. */
internal fun plusSteps(t: LocalDateTime, f: Frequency, times: Long): LocalDateTime = when {
    f.isSubDaily -> Instant.fromEpochMilliseconds(t.toInstant(TimeZone.UTC).toEpochMilliseconds() + f.unit.millis * f.count * times).toLocalDateTime(TimeZone.UTC)
    f.unit == Frequency.Unit.DAY -> t.date.plus(f.count * times, DateTimeUnit.DAY).atTime(t.time)
    f.unit == Frequency.Unit.WEEK -> t.date.plus(7L * f.count * times, DateTimeUnit.DAY).atTime(t.time)
    else -> t.date.plus(f.unit.months.toLong() * f.count * times, DateTimeUnit.MONTH).atTime(t.time)
}

/** The longest a frequency can last, in milliseconds. */
private fun longest(f: Frequency): Long = when {
    f.isSubDaily -> f.unit.millis * f.count
    f.unit == Frequency.Unit.DAY -> 86_400_000L * f.count
    f.unit == Frequency.Unit.WEEK -> 7L * 86_400_000L * f.count
    else -> 31L * 86_400_000L * f.unit.months * f.count
}

private fun utc(ms: Long): LocalDateTime = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.UTC)
private fun utcMillis(t: LocalDateTime): Long = t.toInstant(TimeZone.UTC).toEpochMilliseconds()

/**
 * The rows in windows of time to aggregate, as Polars' `group_by_dynamic`: a window starts at every step of [every]
 * (the first at the earliest time truncated to [every], as resample bins it, plus [offset], moved back by a step
 * while it starts after that time) and lasts [period] (that of [every] by default; longer: the windows overlap, a row
 * then in several), its bounds as [closed] says (the start only by default); the windows from the first until the last
 * time, those without a row left out, labelled as [label] says, within each group of the columns [by] (in the order
 * they first appear; the windows of a group from its own times). The times of an Instant or a DateTimeTz are those of
 * the [timeZone]. Each aggregation gives a data frame of the [by] columns, the window ([on]) and the aggregated
 * columns, which follows the changes of its source. `df.groupByDynamic("time", Frequency.hours(1)).sum("value")`.
 */
fun <C> DataFrame<*, C, *>.groupByDynamic(
    on: C,
    every: Frequency,
    period: Frequency = every,
    offset: Duration = Duration.ZERO,
    closed: Closed = Closed.LEFT,
    label: WindowLabel = WindowLabel.LEFT,
    by: List<C> = emptyList(),
    timeZone: TimeZone = TimeZone.UTC,
): DynamicGroups<C> = DynamicGroups(this, on, every, period, offset, closed, label, by, timeZone)

/** [groupByDynamic] with the frequencies as aliases ([Frequency.parse]): "15min", "2h", "1d", "1w", "1mo", "1q", "1y". */
fun <C> DataFrame<*, C, *>.groupByDynamic(
    on: C,
    every: String,
    period: String = every,
    offset: Duration = Duration.ZERO,
    closed: Closed = Closed.LEFT,
    label: WindowLabel = WindowLabel.LEFT,
    by: List<C> = emptyList(),
    timeZone: TimeZone = TimeZone.UTC,
): DynamicGroups<C> = groupByDynamic(on, Frequency.parse(every), Frequency.parse(period), offset, closed, label, by, timeZone)

/**
 * The windows of [DataFrame.groupByDynamic], to aggregate as the groups of [GroupBy.aggregate].
 *
 * @author Luc Girardin
 */
class DynamicGroups<C> internal constructor(
    private val dataFrame: DataFrame<*, C, *>,
    val on: C,
    val every: Frequency,
    val period: Frequency,
    val offset: Duration,
    val closed: Closed,
    val label: WindowLabel,
    val by: List<C>,
    val timeZone: TimeZone,
) {
    init {
        require(dataFrame.columnIndex.contains(on)) { "No column $on" }
        val type = dataFrame.getColumnClass(on)
        require(type in Resample.TIME_CLASSES) { "The column $on holds ${type.simpleName}, not times (LocalDate, LocalDateTime, Instant or DateTimeTz)" }
        require(type != LocalDate::class || (!every.isSubDaily && !period.isSubDaily)) { "The dates of $on cannot be grouped by $every" }
        for (key in by) require(dataFrame.columnIndex.contains(key)) { "No column $key" }
    }

    /** The aggregations the [block] asks for, in each window (as [GroupBy.aggregate]). */
    fun aggregate(block: GroupAggregations<C>.() -> Unit): DataFrame<Int, C, Any?> {
        val aggregations = GroupAggregations<C>().apply(block).list.toList()
        for (a in aggregations) a.column?.let { require(dataFrame.columnIndex.contains(it)) { "No column $it" } }
        val names = by + on + aggregations.map { it.into }
        require(names.toSet().size == names.size) { "The same column twice: $names (pass into to name an aggregation)" }
        return ComputedFrame(listOf(dataFrame)) { windows(aggregations) }
    }

    /** The sum of the [columns] in each window, of all the columns of numbers if none is given. */
    fun sum(vararg columns: C) = aggregate { numeric(columns).forEach { sum(it) } }
    /** The mean of the [columns] in each window, of all the columns of numbers if none is given. */
    fun mean(vararg columns: C) = aggregate { numeric(columns).forEach { mean(it) } }
    /** The least number of the [columns] in each window, of all the columns of numbers if none is given. */
    fun min(vararg columns: C) = aggregate { numeric(columns).forEach { min(it) } }
    /** The greatest number of the [columns] in each window, of all the columns of numbers if none is given. */
    fun max(vararg columns: C) = aggregate { numeric(columns).forEach { max(it) } }
    /** The median of the [columns] in each window, of all the columns of numbers if none is given. */
    fun median(vararg columns: C) = aggregate { numeric(columns).forEach { median(it) } }

    /** The first values of the [columns] (all the others if none) in each window. */
    fun first(vararg columns: C) = aggregate { (if (columns.isEmpty()) others() else columns.asList()).forEach { first(it) } }

    /** The last values of the [columns] (all the others if none) in each window. */
    fun last(vararg columns: C) = aggregate { (if (columns.isEmpty()) others() else columns.asList()).forEach { last(it) } }

    /** The number of rows in each window, in a column [into]. */
    fun count(into: C) = aggregate { count(into) }

    private fun others(): List<C> = dataFrame.columns().filter { it != on && it !in by }

    private fun numeric(columns: Array<out C>): List<C> =
        if (columns.isNotEmpty()) columns.asList() else others().filter { dataFrame.getColumnClass(it) in ColumnSlice.NUMERIC }

    private fun windows(aggregations: List<GroupAggregation<C>>): ColumnStoreDataFrame<Int, C> {
        val df = dataFrame
        val type = df.getColumnClass(on)
        val time = TimeOf(type, timeZone)
        // the times as those of the time zone, in UTC: the windows by the calendar
        val times = TimesOf(df, on, by, time)
        val offset = offset.inWholeMilliseconds
        val leftClosed = closed == Closed.LEFT || closed == Closed.BOTH
        val rightClosed = closed == Closed.RIGHT || closed == Closed.BOTH
        val reach = longest(period)
        val rows = IntArrayList()
        val codes = IntArrayList()
        val firsts = IntArrayList()
        val labels = ArrayList<Long>()
        var windows = 0
        for (g in 0 until times.groupCount) {
            val start = times.bounds[g]
            val end = times.timed[g]
            if (start == end) continue
            val tMin = times.ms[start]
            val tMax = times.ms[end - 1]
            var bin0 = every.bin(utc(tMin))
            fun windowStart(k: Long) = utcMillis(every.start(bin0 + k)) + offset
            fun windowEnd(k: Long) = utcMillis(plusSteps(every.start(bin0 + k), period, 1)) + offset
            while (windowStart(0) > tMin) bin0--
            var k = 0L
            var lo = start
            var hi = start
            while (true) {
                val s = windowStart(k)
                if (s > tMax) break
                val e = windowEnd(k)
                while (lo < end && (times.ms[lo] < s || (!leftClosed && times.ms[lo] == s))) lo++
                if (hi < lo) hi = lo
                while (hi < end && (times.ms[hi] < e || (rightClosed && times.ms[hi] == e))) hi++
                if (hi > lo) {
                    for (p in lo until hi) { rows.add(times.order[p]); codes.add(windows) }
                    firsts.add(rows.size - (hi - lo))
                    labels.add(when (label) { WindowLabel.LEFT -> s; WindowLabel.RIGHT -> e; WindowLabel.DATAPOINT -> times.ms[lo] })
                    windows++
                    k++
                } else {
                    if (lo >= end) break
                    // the first window that can hold the next time
                    k = maxOf(k + 1, every.bin(utc(times.ms[lo] - offset - reach)) - bin0)
                }
            }
        }
        val addresses = rows.toIntArray()
        val needed = if (aggregations.any { it.kind == GroupAggregation.Kind.CUSTOM }) df.columns().toList()
        else (by + aggregations.mapNotNull { it.column }).distinct()
        val expanded = ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, addresses.size - 1), needed.map { it to df.columnAt(it, addresses) })
        val groups = Groups(windows, codes.toIntArray(), firsts.toIntArray())
        val columns = ArrayList<Pair<C, DataColumn<*>>>()
        for (key in by) columns += key to expanded.columnAt(key, groups.firsts)
        columns += on to dataColumnOf(type, labels.map { time.label(utc(it)) })
        for (a in aggregations) columns += a.into to aggregate(expanded, groups, a)
        return columnStoreOf(*columns.toTypedArray())
    }
}

/**
 * A row at every step of [every] from the earliest time of the column [on] to the latest (within each group of the
 * columns [by], in the order they first appear), as Polars' `upsample`: the rows of the data frame at those times (all
 * of them, those at other times left out), a new row where none, null but for [on] and the [by] columns; to fill
 * after, `.fillNulls(...).forward()`. The steps by the calendar (a month after the 31st of January is the 29th of
 * February, two the 31st of March), the times of an Instant or a DateTimeTz those of the [timeZone]. A view that
 * follows the changes of the data frame, its rows numbered from 0.
 */
fun <C> DataFrame<*, C, *>.upsample(on: C, every: Frequency, by: List<C> = emptyList(), timeZone: TimeZone = TimeZone.UTC): DataFrame<Int, C, Any?> {
    require(columnIndex.contains(on)) { "No column $on" }
    val type = getColumnClass(on)
    require(type in Resample.TIME_CLASSES) { "The column $on holds ${type.simpleName}, not times" }
    require(type != LocalDate::class || !every.isSubDaily) { "The dates of $on cannot be upsampled by $every" }
    for (key in by) require(columnIndex.contains(key)) { "No column $key" }
    val source = this
    return ComputedFrame(listOf(this)) {
        val time = TimeOf(type, timeZone)
        val times = TimesOf(source, on, by, time)
        val addresses = IntArrayList()
        val groupRows = IntArrayList()
        val stamps = ArrayList<LocalDateTime>()
        for (g in 0 until times.groupCount) {
            val start = times.bounds[g]
            val end = times.timed[g]
            if (start == end) continue
            val first = utc(times.ms[start])
            val last = times.ms[end - 1]
            var p = start
            var k = 0L
            while (true) {
                val t = plusSteps(first, every, k)
                val ms = utcMillis(t)
                if (ms > last) break
                while (p < end && times.ms[p] < ms) p++
                if (p < end && times.ms[p] == ms) {
                    while (p < end && times.ms[p] == ms) { addresses.add(times.order[p]); groupRows.add(times.order[start]); stamps.add(t); p++ }
                } else {
                    addresses.add(-1); groupRows.add(times.order[start]); stamps.add(t)
                }
                k++
            }
        }
        val rows = addresses.toIntArray()
        val groupOf = groupRows.toIntArray()
        columnStoreOf(*source.columns().map { c ->
            c to when (c) {
                on -> dataColumnOf(type, stamps.map { time.label(it) })
                in by -> source.columnAt(c, groupOf)
                else -> source.columnAt(c, rows)
            }
        }.toTypedArray())
    }
}

/** [upsample] with the frequency as an alias ([Frequency.parse]): "1h", "1d", "1w", "1mo"… */
fun <C> DataFrame<*, C, *>.upsample(on: C, every: String, by: List<C> = emptyList(), timeZone: TimeZone = TimeZone.UTC): DataFrame<Int, C, Any?> =
    upsample(on, Frequency.parse(every), by, timeZone)
