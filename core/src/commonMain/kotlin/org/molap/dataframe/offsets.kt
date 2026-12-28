/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import org.molap.datetime.DateTimeTz
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * The working days of business offsets: every day but those of the [weekend] (Saturday and Sunday by default) and
 * the [holidays], as pandas' `CustomBusinessDay(weekmask, holidays)`.
 *
 * @author Luc Girardin
 */
class BusinessCalendar(
    val weekend: Set<DayOfWeek> = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY),
    val holidays: Set<LocalDate> = emptySet(),
) {
    init {
        require(weekend.size < 7) { "A week of business days has at least one" }
    }

    /** Whether the [date] is neither in the [weekend] nor one of the [holidays]. */
    fun isBusinessDay(date: LocalDate): Boolean = date.dayOfWeek !in weekend && date !in holidays

    /** The first business day at or after the [date]. */
    internal fun atOrAfter(date: LocalDate): LocalDate {
        var d = date
        while (!isBusinessDay(d)) d = d.plus(1, DateTimeUnit.DAY)
        return d
    }

    /** The last business day at or before the [date]. */
    internal fun atOrBefore(date: LocalDate): LocalDate {
        var d = date
        while (!isBusinessDay(d)) d = d.minus(1, DateTimeUnit.DAY)
        return d
    }

    override fun equals(other: Any?): Boolean = other is BusinessCalendar && other.weekend == weekend && other.holidays == holidays
    override fun hashCode(): Int = weekend.hashCode() * 31 + holidays.hashCode()

    companion object {
        /** Monday to Friday, no holidays. */
        val DEFAULT = BusinessCalendar()
    }
}

/**
 * A date offset, as pandas' `pd.offsets`: added [n] times to a date (subtracted if negative). Of two kinds:
 * - calendar steps ([days], [weeks] without a weekday, [months], [years]), every date on them: Jan 31 + 1 month is
 *   Feb 28 (the day clamped to the month);
 * - anchored offsets ([businessDays], [monthEnd], [monthBegin], [businessMonthEnd], [businessMonthBegin],
 *   [quarterEnd], [quarterBegin], [yearEnd], [yearBegin], [weeks] on a weekday), as pandas: a date not on the offset
 *   counts its rolling to the next (or previous) one as the first step, so that Jan 15 + MonthEnd is Jan 31, and
 *   Jan 31 + MonthEnd is Feb 28; with [n] 0, a date rolls forward ([rollForward]).
 * The times of day are kept. Quarters are those of the calendar (ending in March, June, September and December).
 *
 * @author Luc Girardin
 */
class DateOffset private constructor(
    private val kind: Kind,
    val n: Int,
    private val weekday: DayOfWeek? = null,
    val calendar: BusinessCalendar = BusinessCalendar.DEFAULT,
) {
    private enum class Kind(val alias: String, val anchored: Boolean) {
        DAY("D", false), WEEK("W", false), MONTH("MONTHS", false), YEAR("YEARS", false),
        WEEKDAY("W", true), BUSINESS_DAY("B", true),
        MONTH_END("ME", true), MONTH_BEGIN("MS", true), BUSINESS_MONTH_END("BME", true), BUSINESS_MONTH_BEGIN("BMS", true),
        QUARTER_END("QE", true), QUARTER_BEGIN("QS", true), YEAR_END("YE", true), YEAR_BEGIN("YS", true),
    }

    /** Whether the offset is anchored (its dates not every date). */
    val isAnchored: Boolean get() = kind.anchored

    /** The same offset [n] times in the other direction (`date - offset` in pandas). */
    operator fun unaryMinus(): DateOffset = DateOffset(kind, -n, weekday, calendar)

    /** The same offset [times] times as many. */
    operator fun times(times: Int): DateOffset = DateOffset(kind, n * times, weekday, calendar)

    /** Whether the [date] is on the offset (always for calendar steps). */
    fun isOnOffset(date: LocalDate): Boolean = when (kind) {
        Kind.DAY, Kind.WEEK, Kind.MONTH, Kind.YEAR -> true
        Kind.BUSINESS_DAY -> calendar.isBusinessDay(date)
        else -> date == anchor(period(date))
    }

    /** The [date] moved [n] times by the offset. */
    fun plus(date: LocalDate): LocalDate = when (kind) {
        Kind.DAY -> date.plus(n, DateTimeUnit.DAY)
        Kind.WEEK -> date.plus(7 * n, DateTimeUnit.DAY)
        Kind.MONTH -> date.plus(n, DateTimeUnit.MONTH)
        Kind.YEAR -> date.plus(n, DateTimeUnit.YEAR)
        else -> when {
            n == 0 -> rollForward(date)
            n > 0 -> { var d = date; repeat(n) { d = next(d) }; d }
            else -> { var d = date; repeat(-n) { d = previous(d) }; d }
        }
    }

    /** The [date] if on the offset, else the first date after it that is. */
    fun rollForward(date: LocalDate): LocalDate = if (isOnOffset(date)) date else next(date)

    /** The [date] if on the offset, else the last date before it that is. */
    fun rollBack(date: LocalDate): LocalDate = if (isOnOffset(date)) date else previous(date)

    /** [plus] keeping the time of day. */
    fun plus(t: LocalDateTime): LocalDateTime = LocalDateTime(plus(t.date), t.time)

    /** [rollForward] keeping the time of day. */
    fun rollForward(t: LocalDateTime): LocalDateTime = LocalDateTime(rollForward(t.date), t.time)

    /** [rollBack] keeping the time of day. */
    fun rollBack(t: LocalDateTime): LocalDateTime = LocalDateTime(rollBack(t.date), t.time)

    /**
     * The dates on the offset from [start] (rolled forward onto it, back if [n] is negative) to [end], each the
     * previous one plus the offset, as pandas' `date_range(start, end, freq)`.
     */
    fun range(start: LocalDate, end: LocalDate): List<LocalDate> {
        require(n != 0) { "A range needs an offset that moves: $this" }
        val dates = ArrayList<LocalDate>()
        var d = if (n > 0) rollForward(start) else rollBack(start)
        while (if (n > 0) d <= end else d >= end) {
            dates += d
            d = plus(d)
        }
        return dates
    }

    /** The [periods] first dates of [range] from [start]. */
    fun range(start: LocalDate, periods: Int): List<LocalDate> {
        require(n != 0) { "A range needs an offset that moves: $this" }
        require(periods >= 0) { "A number of periods is at least 0: $periods" }
        var d = if (n > 0) rollForward(start) else rollBack(start)
        return List(periods) { k -> if (k == 0) d else plus(d).also { d = it } }
    }

    // ---- anchored offsets: the anchors of periods (a month, a quarter, a year, a week), in increasing order

    private fun period(date: LocalDate): Long = when (kind) {
        Kind.MONTH_END, Kind.MONTH_BEGIN, Kind.BUSINESS_MONTH_END, Kind.BUSINESS_MONTH_BEGIN -> date.year * 12L + date.month.number - 1
        Kind.QUARTER_END, Kind.QUARTER_BEGIN -> date.year * 4L + (date.month.number - 1) / 3
        Kind.YEAR_END, Kind.YEAR_BEGIN -> date.year.toLong()
        Kind.WEEKDAY -> (date.toEpochDays() - FIRST_MONDAY).floorDiv(7L)
        else -> throw IllegalStateException("$kind has no periods")
    }

    private fun anchor(period: Long): LocalDate = when (kind) {
        Kind.MONTH_BEGIN -> firstOfMonth(period)
        Kind.MONTH_END -> lastOfMonth(period)
        Kind.BUSINESS_MONTH_BEGIN -> calendar.atOrAfter(firstOfMonth(period))
        Kind.BUSINESS_MONTH_END -> calendar.atOrBefore(lastOfMonth(period))
        Kind.QUARTER_BEGIN -> firstOfMonth(period * 3)
        Kind.QUARTER_END -> lastOfMonth(period * 3 + 2)
        Kind.YEAR_BEGIN -> LocalDate(period.toInt(), 1, 1)
        Kind.YEAR_END -> LocalDate(period.toInt(), 12, 31)
        Kind.WEEKDAY -> LocalDate.fromEpochDays(FIRST_MONDAY + period * 7 + weekday!!.isoDayNumber - 1)
        else -> throw IllegalStateException("$kind has no anchors")
    }

    /** The first date on the offset after the [date]. */
    private fun next(date: LocalDate): LocalDate {
        if (kind == Kind.BUSINESS_DAY) return calendar.atOrAfter(date.plus(1, DateTimeUnit.DAY))
        val p = period(date)
        val a = anchor(p)
        return if (a > date) a else anchor(p + 1)
    }

    /** The last date on the offset before the [date]. */
    private fun previous(date: LocalDate): LocalDate {
        if (kind == Kind.BUSINESS_DAY) return calendar.atOrBefore(date.minus(1, DateTimeUnit.DAY))
        val p = period(date)
        val a = anchor(p)
        return if (a < date) a else anchor(p - 1)
    }

    private fun firstOfMonth(month: Long) = LocalDate(month.floorDiv(12L).toInt(), month.mod(12L).toInt() + 1, 1)
    private fun lastOfMonth(month: Long) = firstOfMonth(month + 1).minus(1, DateTimeUnit.DAY)

    override fun toString(): String = when (kind) {
        Kind.WEEKDAY -> "${n}W-${weekday!!.name.take(3)}"
        else -> "$n${kind.alias}"
    }

    override fun equals(other: Any?): Boolean =
        other is DateOffset && other.kind == kind && other.n == n && other.weekday == weekday && other.calendar == calendar

    override fun hashCode(): Int = ((kind.hashCode() * 31 + n) * 31 + weekday.hashCode()) * 31 + calendar.hashCode()

    companion object {
        /** 1970-01-05, the first Monday after the epoch, in days from it. */
        private const val FIRST_MONDAY = 4L

        /** [n] days. */
        fun days(n: Int = 1) = DateOffset(Kind.DAY, n)

        /** [n] weeks of 7 days, or, with a [weekday], [n] times to the next such day (pandas' `Week(weekday=…)`). */
        fun weeks(n: Int = 1, weekday: DayOfWeek? = null) = if (weekday == null) DateOffset(Kind.WEEK, n) else DateOffset(Kind.WEEKDAY, n, weekday)
        /** [n] months, the day clamped to the length of the month. */
        fun months(n: Int = 1) = DateOffset(Kind.MONTH, n)
        /** [n] years, 29 February clamped to the 28th in other years. */
        fun years(n: Int = 1) = DateOffset(Kind.YEAR, n)
        /** [n] business days of the [calendar]. */
        fun businessDays(n: Int = 1, calendar: BusinessCalendar = BusinessCalendar.DEFAULT) = DateOffset(Kind.BUSINESS_DAY, n, calendar = calendar)
        /** The last day of the month, [n] times. */
        fun monthEnd(n: Int = 1) = DateOffset(Kind.MONTH_END, n)
        /** The first day of the month, [n] times. */
        fun monthBegin(n: Int = 1) = DateOffset(Kind.MONTH_BEGIN, n)
        /** The last business day of the month, [n] times. */
        fun businessMonthEnd(n: Int = 1, calendar: BusinessCalendar = BusinessCalendar.DEFAULT) = DateOffset(Kind.BUSINESS_MONTH_END, n, calendar = calendar)
        /** The first business day of the month, [n] times. */
        fun businessMonthBegin(n: Int = 1, calendar: BusinessCalendar = BusinessCalendar.DEFAULT) = DateOffset(Kind.BUSINESS_MONTH_BEGIN, n, calendar = calendar)
        /** The last day of the quarter, [n] times. */
        fun quarterEnd(n: Int = 1) = DateOffset(Kind.QUARTER_END, n)
        /** The first day of the quarter, [n] times. */
        fun quarterBegin(n: Int = 1) = DateOffset(Kind.QUARTER_BEGIN, n)
        /** The last day of the year, [n] times. */
        fun yearEnd(n: Int = 1) = DateOffset(Kind.YEAR_END, n)
        /** The first day of the year, [n] times. */
        fun yearBegin(n: Int = 1) = DateOffset(Kind.YEAR_BEGIN, n)

        private val weekdays = DayOfWeek.entries.associateBy { it.name.take(3) }

        /**
         * The offset of a pandas alias, with a count (1 if none, may be negative): "D", "B", "W" (weeks ending on
         * Sunday, as pandas' "W-SUN"), "W-MON" … "W-SUN", "ME" or "M", "MS", "BME" or "BM", "BMS", "QE" or "Q", "QS",
         * "YE" or "Y" or "A", "YS" or "AS" ("3ME", "-1B", "W-FRI").
         */
        fun parse(alias: String, calendar: BusinessCalendar = BusinessCalendar.DEFAULT): DateOffset {
            val match = Regex("""^\s*(-?\d*)\s*([A-Za-z]+)(?:-([A-Za-z]{3}))?\s*$""").find(alias)
                ?: throw IllegalArgumentException("Not a date offset: $alias")
            val n = match.groupValues[1].let { if (it.isEmpty() || it == "-") (if (it == "-") -1 else 1) else it.toInt() }
            val suffix = match.groupValues[3].uppercase()
            val unit = match.groupValues[2]
            return when (unit) {
                "D" -> days(n)
                "B" -> businessDays(n, calendar)
                "W" -> weeks(n, if (suffix.isEmpty()) DayOfWeek.SUNDAY else weekdays[suffix] ?: throw IllegalArgumentException("Unknown weekday in $alias"))
                "ME", "M" -> monthEnd(n)
                "MS" -> monthBegin(n)
                "BME", "BM" -> businessMonthEnd(n, calendar)
                "BMS" -> businessMonthBegin(n, calendar)
                "QE", "Q" -> quarterEnd(n)
                "QS" -> quarterBegin(n)
                "YE", "Y", "A" -> yearEnd(n)
                "YS", "AS" -> yearBegin(n)
                else -> throw IllegalArgumentException("Unknown date offset: $unit in $alias")
            }.also { if (suffix.isNotEmpty()) require(unit == "W") { "Only weeks take a weekday: $alias" } }
        }
    }
}

/**
 * A column [into] (the [column] itself by default) added or replaced with the dates or times of the [column] moved by
 * the [offset] (as pandas' `df["date"] + offset`), of the same class: LocalDate, LocalDateTime, Instant (in the
 * [timeZone]) or DateTimeTz (in its own); null where null. Computed when first read, and again after any change.
 */
fun <R, C> DataFrame<R, C, *>.offset(column: C, offset: DateOffset, into: C = column, timeZone: TimeZone = TimeZone.UTC): DataFrame<R, C, Any?> =
    moved(this, column, into, timeZone) { offset.plus(it) }

/** [offset] with a pandas alias ([DateOffset.parse]): `df.offset("date", "ME")`. */
fun <R, C> DataFrame<R, C, *>.offset(column: C, alias: String, into: C = column, timeZone: TimeZone = TimeZone.UTC): DataFrame<R, C, Any?> =
    offset(column, DateOffset.parse(alias), into, timeZone)

/** A column [into] with the dates of the [column] rolled forward onto the [offset] (kept if on it), as pandas' `rollforward`. */
fun <R, C> DataFrame<R, C, *>.rollForward(column: C, offset: DateOffset, into: C = column, timeZone: TimeZone = TimeZone.UTC): DataFrame<R, C, Any?> =
    moved(this, column, into, timeZone) { offset.rollForward(it) }

/** A column [into] with the dates of the [column] rolled back onto the [offset] (kept if on it), as pandas' `rollback`. */
fun <R, C> DataFrame<R, C, *>.rollBack(column: C, offset: DateOffset, into: C = column, timeZone: TimeZone = TimeZone.UTC): DataFrame<R, C, Any?> =
    moved(this, column, into, timeZone) { offset.rollBack(it) }

/** A Boolean column [into] telling whether the date of the [column] is on the [offset], as pandas' `is_on_offset`. */
fun <R, C> DataFrame<R, C, *>.isOnOffset(column: C, offset: DateOffset, into: C, timeZone: TimeZone = TimeZone.UTC): DataFrame<R, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    return withComputedColumn(into, Boolean::class) { df ->
        val values = df.readValues(column).toList()
        val on = BooleanArray(values.size) { i -> localOf(values[i], timeZone)?.let { offset.isOnOffset(it.date) } ?: false }
        BooleanColumn(on, NullMask.of(values.size) { values[it] == null })
    }
}

/**
 * An Int column [into] with the number of business days of the [calendar] from the date of the column [from]
 * (included) to that of [to] (excluded), negative if [to] is earlier (counted back from [from], still included), as
 * NumPy's `busday_count`; null where either is.
 */
fun <R, C> DataFrame<R, C, *>.businessDaysBetween(
    from: C,
    to: C,
    into: C,
    calendar: BusinessCalendar = BusinessCalendar.DEFAULT,
    timeZone: TimeZone = TimeZone.UTC,
): DataFrame<R, C, Any?> {
    require(columnIndex.contains(from)) { "No column $from" }
    require(columnIndex.contains(to)) { "No column $to" }
    return withComputedColumn(into, Int::class) { df ->
        val starts = df.readValues(from).toList()
        val ends = df.readValues(to).toList()
        val missing = BooleanArray(starts.size)
        val counts = IntArray(starts.size) { i ->
            val a = localOf(starts[i], timeZone)?.date
            val b = localOf(ends[i], timeZone)?.date
            if (a == null || b == null) { missing[i] = true; 0 } else businessDays(a, b, calendar)
        }
        IntColumn(counts, NullMask.of(starts.size) { missing[it] })
    }
}

/**
 * The business days from [a] (included) to [b] (excluded), whole weeks counted at once; if [b] is before [a], minus
 * those from [a] back to [b] ([a] still included, [b] excluded), as NumPy.
 */
internal fun businessDays(a: LocalDate, b: LocalDate, calendar: BusinessCalendar): Int {
    if (b < a) return -businessDays(b.plus(1, DateTimeUnit.DAY), a.plus(1, DateTimeUnit.DAY), calendar)
    val days = (b.toEpochDays() - a.toEpochDays()).toInt()
    val perWeek = 7 - calendar.weekend.size
    var count = days / 7 * perWeek
    var d = a.plus(days / 7 * 7, DateTimeUnit.DAY)
    while (d < b) {
        if (d.dayOfWeek !in calendar.weekend) count++
        d = d.plus(1, DateTimeUnit.DAY)
    }
    for (h in calendar.holidays) if (h >= a && h < b && h.dayOfWeek !in calendar.weekend) count--
    return count
}

private fun localOf(value: Any?, timeZone: TimeZone): LocalDateTime? = when (value) {
    null -> null
    is LocalDateTime -> value
    is LocalDate -> LocalDateTime(value, kotlinx.datetime.LocalTime(0, 0))
    is Instant -> value.toLocalDateTime(timeZone)
    is DateTimeTz -> value.datetime.toLocalDateTime(value.offset)
    else -> throw IllegalArgumentException("Not a date: $value (${value::class.simpleName})")
}

private fun <R, C> moved(
    dataFrame: DataFrame<R, C, *>,
    column: C,
    into: C,
    timeZone: TimeZone,
    move: (LocalDateTime) -> LocalDateTime,
): DataFrame<R, C, Any?> {
    require(dataFrame.columnIndex.contains(column)) { "No column $column" }
    val type = dataFrame.getColumnClass(column)
    require(type in Resample.TIME_CLASSES) { "The column $column holds ${type.simpleName}, not dates (LocalDate, LocalDateTime, Instant or DateTimeTz)" }
    return dataFrame.withComputedColumn(into, type) { df ->
        val values = df.readValues(column).toList()
        dataColumnOf(type, values.map { v ->
            when (v) {
                null -> null
                is LocalDate -> move(LocalDateTime(v, kotlinx.datetime.LocalTime(0, 0))).date
                is LocalDateTime -> move(v)
                is Instant -> move(v.toLocalDateTime(timeZone)).toInstant(timeZone, TransitionHandler.USE_OFFSET_BEFORE)
                is DateTimeTz -> DateTimeTz(move(v.datetime.toLocalDateTime(v.offset)).toInstant(v.offset, TransitionHandler.USE_OFFSET_BEFORE), v.offset)
                else -> throw IllegalArgumentException("Not a date in $column: $v (${v::class.simpleName})")
            }
        })
    }
}
