/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlinx.datetime.FixedOffsetTimeZone
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.number
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import org.molap.datetime.DateTimeTz
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * The span of the bins of [DataFrame.resample]: [count] times a [unit]. The bins start at whole multiples of it from
 * midnight of 1970-01-01 (as pandas' `origin="epoch"`); weeks start on Mondays, months on their first day, quarters
 * in January, April, July and October, years in January. A bin is labelled by its start (as pandas' "MS", "QS",
 * "YS", and as its "W-MON" weeks labelled on the Monday).
 *
 * @author Luc Girardin
 */
class Frequency private constructor(val unit: Unit, val count: Int) {
    /** The unit of a [Frequency]. */
    enum class Unit(internal val millis: Long, internal val months: Int) {
        MILLISECOND(1, 0), SECOND(1_000, 0), MINUTE(60_000, 0), HOUR(3_600_000, 0), DAY(86_400_000, 0), WEEK(0, 0),
        MONTH(0, 1), QUARTER(0, 3), YEAR(0, 12),
    }

    init {
        require(count >= 1) { "A frequency counts at least one $unit: $count" }
    }

    /** Whether the bins are shorter than a day (the times of a day then matter). */
    val isSubDaily: Boolean get() = unit < Unit.DAY

    /** The bin of the time [t]: the number of bins from the origin, negative before 1970. */
    internal fun bin(t: LocalDateTime): Long = when {
        isSubDaily -> t.toInstant(TimeZone.UTC).toEpochMilliseconds().floorDiv(unit.millis * count)
        unit == Unit.DAY -> t.date.toEpochDays().floorDiv(count.toLong())
        unit == Unit.WEEK -> (t.date.toEpochDays() - FIRST_MONDAY).floorDiv(7L * count)
        else -> ((t.year - 1970) * 12L + t.month.number - 1).floorDiv(unit.months.toLong() * count)
    }

    /** Whether [binOfMillis] bins the times: bins of days at most (not of months, quarters or years). */
    internal val binsByMillis: Boolean get() = unit <= Unit.WEEK

    /**
     * The bin of a time given as the milliseconds of its date and time from 1970-01-01 00:00 (its local time as if in
     * UTC), as [bin] bins it, for bins of a week at most ([binsByMillis]): no date or time made.
     */
    internal fun binOfMillis(local: Long): Long = when {
        isSubDaily -> local.floorDiv(unit.millis * count)
        unit == Unit.DAY -> local.floorDiv(DAY_MILLIS).floorDiv(count.toLong())
        else -> (local.floorDiv(DAY_MILLIS) - FIRST_MONDAY).floorDiv(7L * count)
    }

    /** The start of the [bin] as the milliseconds of its local time from 1970-01-01 00:00, for [binsByMillis]. */
    internal fun startMillis(bin: Long): Long = when {
        isSubDaily -> bin * unit.millis * count
        unit == Unit.DAY -> bin * count * DAY_MILLIS
        else -> (FIRST_MONDAY + bin * 7 * count) * DAY_MILLIS
    }

    /** The start of the [bin]. */
    internal fun start(bin: Long): LocalDateTime = when {
        isSubDaily -> Instant.fromEpochMilliseconds(bin * unit.millis * count).toLocalDateTime(TimeZone.UTC)
        unit == Unit.DAY -> LocalDate.fromEpochDays(bin * count).atTime(0, 0)
        unit == Unit.WEEK -> LocalDate.fromEpochDays(FIRST_MONDAY + bin * 7 * count).atTime(0, 0)
        else -> {
            val months = bin * unit.months * count
            LocalDate((1970 + months.floorDiv(12L)).toInt(), months.mod(12L).toInt() + 1, 1).atTime(0, 0)
        }
    }

    override fun toString(): String = "$count ${unit.name.lowercase()}${if (count > 1) "s" else ""}"
    override fun equals(other: Any?): Boolean = other is Frequency && other.unit == unit && other.count == count
    override fun hashCode(): Int = unit.hashCode() * 31 + count

    companion object {
        /** 1970-01-05, the first Monday after the epoch, in days from it. */
        private const val FIRST_MONDAY = 4L

        private const val DAY_MILLIS = 86_400_000L

        /** Bins of [count] milliseconds. */
        fun milliseconds(count: Int = 1) = Frequency(Unit.MILLISECOND, count)
        /** Bins of [count] seconds. */
        fun seconds(count: Int = 1) = Frequency(Unit.SECOND, count)
        /** Bins of [count] minutes. */
        fun minutes(count: Int = 1) = Frequency(Unit.MINUTE, count)
        /** Bins of [count] hours. */
        fun hours(count: Int = 1) = Frequency(Unit.HOUR, count)
        /** Bins of [count] days. */
        fun days(count: Int = 1) = Frequency(Unit.DAY, count)
        /** Bins of [count] weeks, from Monday. */
        fun weeks(count: Int = 1) = Frequency(Unit.WEEK, count)
        /** Bins of [count] months. */
        fun months(count: Int = 1) = Frequency(Unit.MONTH, count)
        /** Bins of [count] quarters. */
        fun quarters(count: Int = 1) = Frequency(Unit.QUARTER, count)
        /** Bins of [count] years. */
        fun years(count: Int = 1) = Frequency(Unit.YEAR, count)

        private val units = mapOf(
            "ms" to Unit.MILLISECOND, "L" to Unit.MILLISECOND, "s" to Unit.SECOND, "S" to Unit.SECOND,
            "min" to Unit.MINUTE, "T" to Unit.MINUTE, "h" to Unit.HOUR, "H" to Unit.HOUR, "D" to Unit.DAY, "d" to Unit.DAY,
            "W" to Unit.WEEK, "M" to Unit.MONTH, "MS" to Unit.MONTH, "Q" to Unit.QUARTER, "QS" to Unit.QUARTER,
            "Y" to Unit.YEAR, "YS" to Unit.YEAR, "A" to Unit.YEAR, "AS" to Unit.YEAR,
            // Polars' "1mo", "1w", "1q", "1y" ("1d", "1h", "1s", "1ms" above; its "1m", minutes, is pandas' months)
            "mo" to Unit.MONTH, "w" to Unit.WEEK, "q" to Unit.QUARTER, "y" to Unit.YEAR,
        )

        /**
         * The frequency of a pandas-like alias: a count (1 if none) and a unit: "ms", "s", "min", "h", "D", "W",
         * "M" or "MS", "Q" or "QS", "Y" or "YS" ("15min", "2h", "W", "3MS"), or as Polars writes them: "1d", "1w",
         * "1mo", "1q", "1y" (but not its "1m", minutes, "M" being months here). The bins are always labelled by their
         * start, even for "M", "Q" and "Y", which pandas labels by their end.
         */
        fun parse(alias: String): Frequency {
            val match = Regex("""^\s*(\d*)\s*([A-Za-z]+)\s*$""").find(alias) ?: throw IllegalArgumentException("Not a frequency: $alias")
            val unit = units[match.groupValues[2]] ?: throw IllegalArgumentException("Unknown unit of frequency: $alias (${units.keys.joinToString()})")
            return Frequency(unit, match.groupValues[1].ifEmpty { "1" }.toInt())
        }
    }
}

/**
 * The rows binned by the times of the column [on] (LocalDate, LocalDateTime, Instant or DateTimeTz) into bins of the
 * [frequency], to aggregate, as pandas' `resample`: `df.resample("date", "W").sum("sales")`. The times of an Instant or
 * a DateTimeTz are those of the [timeZone]. Each bin from the first to the last is a row, labelled by its start, the
 * empty ones too unless not [fillEmpty] (their sums and counts 0, their other aggregations null).
 */
fun <C> DataFrame<*, C, *>.resample(on: C, frequency: Frequency, timeZone: TimeZone = TimeZone.UTC, fillEmpty: Boolean = true): Resample<C> =
    Resample(this, emptyList(), on, frequency, timeZone, fillEmpty)

/** [resample] with the frequency of a pandas-like alias ([Frequency.parse]): "15min", "h", "D", "W", "MS", "QS", "YS". */
fun <C> DataFrame<*, C, *>.resample(on: C, frequency: String, timeZone: TimeZone = TimeZone.UTC, fillEmpty: Boolean = true): Resample<C> =
    resample(on, Frequency.parse(frequency), timeZone, fillEmpty)

/**
 * The bins of [DataFrame.resample] (or of [GroupBy.resample], within each group, the groups in the order of their
 * keys): each aggregation gives a data frame of the keys, the bin ([on], its start) and the aggregated columns, which
 * follows the changes of its source.
 *
 * @author Luc Girardin
 */
class Resample<C> internal constructor(
    private val dataFrame: DataFrame<*, C, *>,
    private val keys: List<C>,
    val on: C,
    val frequency: Frequency,
    val timeZone: TimeZone,
    val fillEmpty: Boolean,
) {
    init {
        require(dataFrame.columnIndex.contains(on)) { "No column $on" }
        val type = dataFrame.getColumnClass(on)
        require(type in TIME_CLASSES) { "The column $on holds ${type.simpleName}, not times (LocalDate, LocalDateTime, Instant or DateTimeTz)" }
        require(type != LocalDate::class || !frequency.isSubDaily) { "The dates of $on cannot be binned by $frequency" }
    }

    /** The aggregations the [block] asks for, in each bin (as [GroupBy.aggregate]). */
    fun aggregate(block: GroupAggregations<C>.() -> Unit): DataFrame<Int, C, Any?> =
        ResampledDataFrame(dataFrame, keys, on, frequency, timeZone, fillEmpty, GroupAggregations<C>().apply(block).list.toList())

    /** The sums of the [columns] (all the numeric ones but the keys if none) in each bin. */
    fun sum(vararg columns: C) = aggregate { numeric(columns).forEach { sum(it) } }

    /** The means of the [columns] (all the numeric ones but the keys if none) in each bin. */
    fun mean(vararg columns: C) = aggregate { numeric(columns).forEach { mean(it) } }

    /** The smallest values of the [columns] (all the numeric ones but the keys if none) in each bin. */
    fun min(vararg columns: C) = aggregate { numeric(columns).forEach { min(it) } }

    /** The largest values of the [columns] (all the numeric ones but the keys if none) in each bin. */
    fun max(vararg columns: C) = aggregate { numeric(columns).forEach { max(it) } }

    /** The medians of the [columns] (all the numeric ones but the keys if none) in each bin. */
    fun median(vararg columns: C) = aggregate { numeric(columns).forEach { median(it) } }

    /** The first values of the [columns] (all the others but the keys if none) in each bin, as pandas' `first`. */
    fun first(vararg columns: C) = aggregate { (if (columns.isEmpty()) others() else columns.asList()).forEach { first(it) } }

    /** The number of rows in each bin, in a column [into]. */
    fun count(into: C) = aggregate { count(into) }

    private fun others(): List<C> = dataFrame.columns().filter { it != on && it !in keys }

    private fun numeric(columns: Array<out C>): List<C> =
        if (columns.isNotEmpty()) columns.asList() else others().filter { dataFrame.getColumnClass(it) in ColumnSlice.NUMERIC }

    internal companion object {
        val TIME_CLASSES: Set<KClass<*>> = setOf(LocalDate::class, LocalDateTime::class, Instant::class, DateTimeTz::class)
    }
}

/**
 * The times of a column as those of a [timeZone], and back: its bins labelled with values of its class.
 *
 * @author Luc Girardin
 */
internal class TimeOf(private val type: KClass<*>, private val timeZone: TimeZone) {
    fun local(value: Any?): LocalDateTime? = when (value) {
        null -> null
        is LocalDateTime -> value
        is LocalDate -> value.atTime(0, 0)
        is Instant -> value.toLocalDateTime(timeZone)
        is DateTimeTz -> value.datetime.toLocalDateTime(timeZone)
        else -> throw IllegalArgumentException("Not a time: $value (${value::class.simpleName})")
    }

    fun label(start: LocalDateTime): Any = when (type) {
        LocalDate::class -> start.date
        Instant::class -> start.toInstant(timeZone, TransitionHandler.USE_OFFSET_BEFORE)
        DateTimeTz::class -> DateTimeTz(start.toInstant(timeZone, TransitionHandler.USE_OFFSET_BEFORE), timeZone)
        else -> start
    }
}

private const val NONE = 0
private const val MIN_DOUBLE = 1
private const val MAX_DOUBLE = 2
private const val MIN_LONG = 3
private const val MAX_LONG = 4
private const val SUM_DOUBLE = 5
private const val SUM_LONG = 6
private val INTEGER_TYPES: Set<KClass<*>> = setOf(Int::class, Long::class, Short::class, Byte::class)

private class ResampledDataFrame<C>(
    private val source: DataFrame<*, C, *>,
    private val keys: List<C>,
    private val on: C,
    private val frequency: Frequency,
    private val timeZone: TimeZone,
    private val fillEmpty: Boolean,
    private val aggregations: List<GroupAggregation<C>>,
) : DerivedDataFrame<Int, C, ColumnStoreDataFrame<Int, C>>(listOf(source)), ColumnarDataFrame<C>, SlicedDataFrame<C> {
    init {
        for (a in aggregations) a.column?.let { require(source.columnIndex.contains(it)) { "No column $it" } }
    }

    override val holdsValues: Boolean get() = true

    override fun computeLayout(): ColumnStoreDataFrame<Int, C> {
        val type = source.getColumnClass(on)
        val time = TimeOf(type, timeZone)
        byPartials(type, time)?.let { return it }
        // the column of the times replaced by the number of their bin, the rows grouped by the keys and it, in order
        val binned = source.withComputedColumn(on, Long::class) { df -> bins(df, type, time) }
        val grouped = GroupBy(binned, keys + on, GroupOrder.KEYS).aggregate { list.addAll(aggregations) }
        val n = grouped.rowCount
        val keyValues = keys.map { k -> grouped.readValues(k).toList() }
        val bins = grouped.readValues(on).toList()
        val values = aggregations.map { a -> grouped.readValues(a.into).toList() }
        val empty = aggregations.map { a ->
            when (a.kind) {
                GroupAggregation.Kind.SUM, GroupAggregation.Kind.COUNT, GroupAggregation.Kind.COUNT_DISTINCT -> zero(grouped.getColumnClass(a.into))
                else -> null
            }
        }

        val outKeys = keys.map { ArrayList<Any?>() }
        val outBins = ArrayList<Any?>()
        val outValues = aggregations.map { ArrayList<Any?>() }
        fun emit(keyRow: Int, bin: Long, row: Int) {
            for (k in keys.indices) outKeys[k] += keyValues[k][keyRow]
            outBins += time.label(frequency.start(bin))
            for (a in aggregations.indices) outValues[a] += if (row < 0) empty[a] else values[a][row]
        }
        var i = 0
        while (i < n) {
            val first = i
            var next: Long? = null
            while (i < n && keys.indices.all { keyValues[it][i] == keyValues[it][first] }) {
                val bin = bins[i] as Long?
                if (bin != null) {
                    if (fillEmpty && next != null) while (next < bin) emit(first, next++, -1)
                    emit(first, bin, i)
                    next = bin + 1
                }
                i++
            }
        }

        val columns = ArrayList<Pair<C, DataColumn<*>>>()
        for (k in keys.indices) columns += keys[k] to dataColumnOf(grouped.getColumnClass(keys[k]), outKeys[k])
        columns += on to dataColumnOf(type, outBins)
        for (a in aggregations.indices) columns += aggregations[a].into to dataColumnOf(grouped.getColumnClass(aggregations[a].into), outValues[a])
        return columnStoreOf(*columns.toTypedArray())
    }

    /**
     * The bin of the time of each row (null where none), in chunks: for bins of a week at most and times whose local
     * time needs no time zone (LocalDate, LocalDateTime) or one of a fixed offset (as UTC), from the milliseconds of
     * the times ([Frequency.binOfMillis]); else from their date and time in the time zone ([Frequency.bin]).
     */
    private fun bins(df: DataFrame<*, C, *>, type: KClass<*>, time: TimeOf): LongColumn {
        val n = df.rowCount
        val slice = df.columnSlice(on)
        val values = if (slice == null) df.readValues(on) else null
        val bins = LongArray(n)
        val nulls = BooleanArray(n)
        val zone = timeZone
        // the offset of the local times from UTC, in milliseconds; null if it changes (or if the bins are calendar ones)
        val offset: Long? = when {
            !frequency.binsByMillis -> null
            type == LocalDate::class || type == LocalDateTime::class -> 0L
            zone is FixedOffsetTimeZone -> zone.offset.totalSeconds * 1000L
            else -> null
        }
        val any = overBlocks(n, joinChunks(n)) { _, from, to ->
            val missing = BooleanArray(1)
            inBlocks(from, to) { a, b -> for (i in a until b) {
                val v = if (slice != null) slice[i] else values!![i]
                if (v == null) { nulls[i] = true; missing[0] = true; continue }
                bins[i] = if (offset != null) {
                    frequency.binOfMillis(when (v) {
                        is Instant -> v.toEpochMilliseconds() + offset
                        is DateTimeTz -> v.datetime.toEpochMilliseconds() + offset
                        is LocalDateTime -> v.toInstant(TimeZone.UTC).toEpochMilliseconds()
                        is LocalDate -> v.toEpochDays() * 86_400_000L
                        else -> throw IllegalArgumentException("Not a time: $v (${v::class.simpleName})")
                    })
                } else {
                    frequency.bin(time.local(v)!!)
                }
            } }
            missing[0]
        }
        return LongColumn(bins, if (any.any { it }) flagMask(nulls) else null)
    }

    /**
     * The resampled rows (as the general grouping by the keys and the bins gives them) from one pass over the rows in
     * chunks (in parallel), each chunk on its own: a partial row for each series (the values of the [keys]) and bin of
     * the chunk (null bins left out), with its first and its last row, the row of its lowest and of its highest number,
     * its sums. The partial rows then sorted by series (in the order of their keys, as [GroupOrder.KEYS]) and bin,
     * stably (those of one series and bin in the order of their chunks), and merged: the first row of the first, the
     * last of the last, the lowest of the lowest (the first of equal ones), the sum of the sums. Each value read where
     * its row is, as [GroupBy.aggregate] reads it. Null where they cannot be: other kinds of aggregations, numbers not
     * in a column of doubles, ints or longs, many series, many bins (little to gain), bins of a series that are not in
     * order within a chunk (where the first row of a partial row would no longer give the order of its last), or NaN
     * among the numbers of a lowest or highest (NaN where it is the first number of the series and bin, else the best
     * of the others: a partial row cannot keep both).
     */
    private fun byPartials(type: KClass<*>, time: TimeOf): ColumnStoreDataFrame<Int, C>? {
        val n = source.rowCount
        val m = aggregations.size
        if (n == 0) return null
        val names = keys + on + aggregations.map { it.into }
        if (names.toSet().size != names.size) return null
        // the kind of each aggregation and the numbers it reads (none for the first and last values)
        val tags = IntArray(m)
        val doubles = arrayOfNulls<DoubleArray>(m)
        val ints = arrayOfNulls<IntArray>(m)
        val longs = arrayOfNulls<LongArray>(m)
        val nulls = arrayOfNulls<NullMask>(m)
        val addresses = arrayOfNulls<IntArray>(m)
        for (j in 0 until m) {
            val a = aggregations[j]
            if (a.custom != null || a.type != null || a.other != null) return null
            if (a.kind == GroupAggregation.Kind.FIRST || a.kind == GroupAggregation.Kind.LAST) { tags[j] = NONE; continue }
            val slice = source.columnSlice(a.column ?: return null) ?: return null
            val integers = source.getColumnClass(a.column) in INTEGER_TYPES
            when (val c = slice.column) {
                is DoubleColumn -> if (integers) return null else { doubles[j] = c.values; nulls[j] = c.nulls }
                is IntColumn -> if (!integers) return null else { ints[j] = c.values; nulls[j] = c.nulls }
                is LongColumn -> if (!integers) return null else { longs[j] = c.values; nulls[j] = c.nulls }
                else -> return null
            }
            addresses[j] = slice.addresses
            val ofDoubles = doubles[j] != null
            tags[j] = when (a.kind) {
                GroupAggregation.Kind.MIN -> if (ofDoubles) MIN_DOUBLE else MIN_LONG
                GroupAggregation.Kind.MAX -> if (ofDoubles) MAX_DOUBLE else MAX_LONG
                GroupAggregation.Kind.SUM -> if (ofDoubles) SUM_DOUBLE else SUM_LONG
                else -> return null
            }
        }
        val chunks = joinChunks(n)
        val series = source.groups(keys)
        val k = series.count
        // a slot for each series in each chunk: not for many more series than rows in a chunk
        if (k.toLong() * chunks > n) return null
        val codes = series.codes
        val binned = bins(source, type, time)
        val bins = binned.values
        val noBins = binned.nulls

        // the partial rows of each chunk, counted; -1 where the bins of a series are not in order
        val counts = overBlocks(n, chunks) { _, from, to ->
            val current = LongArray(k)
            val open = BooleanArray(k)
            // how many, and 1 where out of order
            val count = IntArray(2)
            inBlocks(from, to) { a, z ->
                for (i in a until z) {
                    if (noBins != null && noBins[i]) continue
                    val g = codes[i]
                    val b = bins[i]
                    if (!open[g] || b != current[g]) {
                        if (open[g] && b < current[g]) count[1] = 1
                        open[g] = true
                        current[g] = b
                        count[0]++
                    }
                }
            }
            if (count[1] != 0) -1 else count[0]
        }
        if (counts.any { it < 0 }) return null
        val total = counts.sum()
        if (total > n / 4) return null
        val starts = IntArray(chunks)
        for (c in 1 until chunks) starts[c] = starts[c - 1] + counts[c - 1]

        val firstRows = IntArray(total)
        val lastRows = IntArray(total)
        val partialBins = LongArray(total)
        // the row of the lowest or highest number of each partial row (-1: none), that number, the sums
        val bestRows = Array(m) { j -> if (tags[j] in MIN_DOUBLE..MAX_LONG) IntArray(total) { -1 } else null }
        val bestDoubles = Array(m) { j -> if (tags[j] == MIN_DOUBLE || tags[j] == MAX_DOUBLE) DoubleArray(total) else null }
        val bestLongs = Array(m) { j -> if (tags[j] == MIN_LONG || tags[j] == MAX_LONG) LongArray(total) else null }
        val sumDoubles = Array(m) { j -> if (tags[j] == SUM_DOUBLE) DoubleArray(total) else null }
        val sumLongs = Array(m) { j -> if (tags[j] == SUM_LONG) LongArray(total) else null }
        val nan = overBlocks(n, chunks) { c, from, to ->
            val nan = BooleanArray(1)
            val slot = IntArray(k) { -1 }
            val last = intArrayOf(starts[c])
            inBlocks(from, to) { a, z -> for (i in a until z) {
                if (noBins != null && noBins[i]) continue
                val g = codes[i]
                val b = bins[i]
                var p = slot[g]
                if (p < 0 || partialBins[p] != b) {
                    p = last[0]++
                    slot[g] = p
                    firstRows[p] = i
                    partialBins[p] = b
                }
                lastRows[p] = i
                for (j in 0 until m) {
                    val tag = tags[j]
                    if (tag == NONE) continue
                    val at = addresses[j]
                    val r = if (at == null) i else at[i]
                    val mask = nulls[j]
                    if (r < 0 || (mask != null && mask[r])) continue
                    val d = doubles[j]
                    if (d != null) {
                        val v = d[r]
                        if (tag == SUM_DOUBLE) {
                            sumDoubles[j]!![p] += v
                        } else {
                            // as GroupBy.aggregate: the first number kept, then only one beyond it (with a NaN, left to it: see below)
                            if (v.isNaN()) nan[0] = true
                            val rows = bestRows[j]!!
                            val best = bestDoubles[j]!!
                            if (rows[p] < 0 || (if (tag == MAX_DOUBLE) v > best[p] else v < best[p])) { best[p] = v; rows[p] = i }
                        }
                    } else {
                        val iv = ints[j]
                        val v = if (iv != null) iv[r].toLong() else longs[j]!![r]
                        if (tag == SUM_LONG) {
                            sumLongs[j]!![p] += v
                        } else {
                            val rows = bestRows[j]!!
                            val best = bestLongs[j]!!
                            if (rows[p] < 0 || (if (tag == MAX_LONG) v > best[p] else v < best[p])) { best[p] = v; rows[p] = i }
                        }
                    }
                }
            } }
            nan[0]
        }
        if (nan.any { it }) return null

        // the partial rows sorted by series (in the order of their keys) and bin, stably
        val rank = IntArray(k)
        val order = if (keys.isEmpty()) IntArray(k) { it } else groupOrder(source, keys, series, GroupOrder.KEYS)
        for (r in order.indices) rank[order[r]] = r
        var lowest = Long.MAX_VALUE
        var highest = Long.MIN_VALUE
        for (b in partialBins) { if (b < lowest) lowest = b; if (b > highest) highest = b }
        val span = highest - lowest + 1
        if (span <= 0 || span > Long.MAX_VALUE / k) return null
        val sorted = IntArray(total) { it }
        radixSort(sorted, LongArray(total) { rank[codes[firstRows[it]]] * span + (partialBins[it] - lowest) })

        // merged: a group for each series and bin
        val groupFirsts = IntArray(total)
        val groupLasts = IntArray(total)
        val groupBins = LongArray(total)
        val groupSeries = IntArray(total)
        val groupBest = Array(m) { j -> if (bestRows[j] != null) IntArray(total) { -1 } else null }
        val groupBestDoubles = Array(m) { j -> if (bestDoubles[j] != null) DoubleArray(total) else null }
        val groupBestLongs = Array(m) { j -> if (bestLongs[j] != null) LongArray(total) else null }
        val groupSumDoubles = Array(m) { j -> if (sumDoubles[j] != null) DoubleArray(total) else null }
        val groupSumLongs = Array(m) { j -> if (sumLongs[j] != null) LongArray(total) else null }
        var groups = 0
        for (q in sorted) {
            val g = codes[firstRows[q]]
            val b = partialBins[q]
            val at = groups - 1
            val same = at >= 0 && groupSeries[at] == g && groupBins[at] == b
            val x = if (same) at else groups++
            if (!same) { groupFirsts[x] = firstRows[q]; groupBins[x] = b; groupSeries[x] = g }
            groupLasts[x] = lastRows[q]
            for (j in 0 until m) {
                val rows = groupBest[j]
                if (rows != null) {
                    val row = bestRows[j]!![q]
                    if (row < 0) continue
                    val doublesOf = bestDoubles[j]
                    val better = if (rows[x] < 0) true else if (doublesOf != null) {
                        val v = doublesOf[q]
                        if (tags[j] == MAX_DOUBLE) v > groupBestDoubles[j]!![x] else v < groupBestDoubles[j]!![x]
                    } else {
                        val v = bestLongs[j]!![q]
                        if (tags[j] == MAX_LONG) v > groupBestLongs[j]!![x] else v < groupBestLongs[j]!![x]
                    }
                    if (better) {
                        rows[x] = row
                        if (doublesOf != null) groupBestDoubles[j]!![x] = doublesOf[q] else groupBestLongs[j]!![x] = bestLongs[j]!![q]
                    }
                }
                sumDoubles[j]?.let { groupSumDoubles[j]!![x] += it[q] }
                sumLongs[j]?.let { groupSumLongs[j]!![x] += it[q] }
            }
        }

        // a row for each group, and with [fillEmpty] one for each bin between two of a series (-1: none)
        var size = groups
        if (fillEmpty) for (x in 1 until groups) if (groupSeries[x] == groupSeries[x - 1]) size += (groupBins[x] - groupBins[x - 1] - 1).toInt()
        val rowGroups = IntArray(size)
        val rowBins = LongArray(size)
        val rowSeries = IntArray(size)
        var o = 0
        for (x in 0 until groups) {
            if (fillEmpty && x > 0 && groupSeries[x] == groupSeries[x - 1]) {
                var b = groupBins[x - 1] + 1
                while (b < groupBins[x]) { rowGroups[o] = -1; rowBins[o] = b++; rowSeries[o] = series.firsts[groupSeries[x]]; o++ }
            }
            rowGroups[o] = x; rowBins[o] = groupBins[x]; rowSeries[o] = series.firsts[groupSeries[x]]; o++
        }
        fun rowsOf(of: IntArray) = IntArray(size) { val x = rowGroups[it]; if (x < 0) -1 else of[x] }

        val columns = ArrayList<Pair<C, DataColumn<*>>>()
        for (key in keys) columns += key to source.columnAt(key, rowSeries)
        // the starts of the bins: of instants in a time zone of a fixed offset, from their milliseconds
        val zone = timeZone
        val offset = if (frequency.binsByMillis && zone is FixedOffsetTimeZone && (type == Instant::class || type == DateTimeTz::class)) zone.offset.totalSeconds * 1000L else null
        columns += on to dataColumnOf(type, List(size) {
            if (offset == null) time.label(frequency.start(rowBins[it])) else {
                val instant = Instant.fromEpochMilliseconds(frequency.startMillis(rowBins[it]) - offset)
                if (type == Instant::class) instant else DateTimeTz(instant, zone)
            }
        })
        for (j in 0 until m) {
            val a = aggregations[j]
            columns += a.into to when (a.kind) {
                GroupAggregation.Kind.FIRST -> source.columnAt(a.column!!, rowsOf(groupFirsts))
                GroupAggregation.Kind.LAST -> source.columnAt(a.column!!, rowsOf(groupLasts))
                GroupAggregation.Kind.SUM -> groupSumDoubles[j]?.let { v -> DoubleColumn(DoubleArray(size) { val x = rowGroups[it]; if (x < 0) 0.0 else v[x] }) }
                    ?: groupSumLongs[j]!!.let { v -> LongColumn(LongArray(size) { val x = rowGroups[it]; if (x < 0) 0L else v[x] }) }
                else -> source.columnAt(a.column!!, rowsOf(groupBest[j]!!))
            }
        }
        return columnStoreOf(*columns.toTypedArray())
    }

    private fun zero(type: KClass<*>): Any? = when (type) {
        Long::class -> 0L
        Int::class -> 0
        Double::class -> 0.0
        Float::class -> 0.0f
        else -> null
    }

    override val rowIndex: UniqueIndex<Int> get() = layout.rowIndex
    override val columnIndex: UniqueIndex<C> get() = layout.columnIndex
    override fun getRowClass(row: Int): KClass<*>? = Any::class
    override fun getColumnClass(column: C): KClass<*> = layout.getColumnClass(column)
    override fun getColumnName(column: C): String? = layout.getColumnName(column)
    override fun getValueAt(row: Int, column: C): Any? = layout.getValueAt(row, column)
    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean = layout.readColumn(column, from, to, into)
    override fun readDoubles(column: C, from: Int, to: Int, into: DoubleArray): Boolean = layout.readDoubles(column, from, to, into)
    override fun columnSlice(column: C): ColumnSlice? = layout.columnSlice(column)
}
