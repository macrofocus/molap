/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.toInstant
import org.molap.datetime.DateTimeTz
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** Date offsets: the dates pandas 3.1 (and NumPy's busday_count) gives. */
class DateOffsetTest {
    private val dates = listOf("2026-01-15", "2026-01-31", "2026-02-27", "2026-02-28", "2026-03-31", "2026-01-03", "2026-12-31", "2026-01-01").map(LocalDate::parse)

    private fun check(offset: DateOffset, expected: String) {
        assertEquals(expected.split(" ").map(LocalDate::parse), dates.map { offset.plus(it) }, "$offset")
    }

    @Test
    fun monthsQuartersAndYears() {
        check(DateOffset.monthEnd(), "2026-01-31 2026-02-28 2026-02-28 2026-03-31 2026-04-30 2026-01-31 2027-01-31 2026-01-31")
        check(DateOffset.monthEnd(-1), "2025-12-31 2025-12-31 2026-01-31 2026-01-31 2026-02-28 2025-12-31 2026-11-30 2025-12-31")
        check(DateOffset.monthEnd(0), "2026-01-31 2026-01-31 2026-02-28 2026-02-28 2026-03-31 2026-01-31 2026-12-31 2026-01-31")
        check(DateOffset.monthEnd(2), "2026-02-28 2026-03-31 2026-03-31 2026-04-30 2026-05-31 2026-02-28 2027-02-28 2026-02-28")
        check(DateOffset.monthBegin(), "2026-02-01 2026-02-01 2026-03-01 2026-03-01 2026-04-01 2026-02-01 2027-01-01 2026-02-01")
        check(DateOffset.monthBegin(-1), "2026-01-01 2026-01-01 2026-02-01 2026-02-01 2026-03-01 2026-01-01 2026-12-01 2025-12-01")
        check(DateOffset.quarterEnd(), "2026-03-31 2026-03-31 2026-03-31 2026-03-31 2026-06-30 2026-03-31 2027-03-31 2026-03-31")
        check(DateOffset.quarterEnd(-1), "2025-12-31 2025-12-31 2025-12-31 2025-12-31 2025-12-31 2025-12-31 2026-09-30 2025-12-31")
        check(DateOffset.quarterBegin(), "2026-04-01 2026-04-01 2026-04-01 2026-04-01 2026-04-01 2026-04-01 2027-01-01 2026-04-01")
        check(DateOffset.yearEnd(), "2026-12-31 2026-12-31 2026-12-31 2026-12-31 2026-12-31 2026-12-31 2027-12-31 2026-12-31")
        check(DateOffset.yearBegin(), "2027-01-01 2027-01-01 2027-01-01 2027-01-01 2027-01-01 2027-01-01 2027-01-01 2027-01-01")
        check(DateOffset.yearBegin(-1), "2026-01-01 2026-01-01 2026-01-01 2026-01-01 2026-01-01 2026-01-01 2026-01-01 2025-01-01")
        check(DateOffset.months(1), "2026-02-15 2026-02-28 2026-03-27 2026-03-28 2026-04-30 2026-02-03 2027-01-31 2026-02-01")
        check(DateOffset.years(1), "2027-01-15 2027-01-31 2027-02-27 2027-02-28 2027-03-31 2027-01-03 2027-12-31 2027-01-01")
    }

    @Test
    fun businessDays() {
        check(DateOffset.businessDays(), "2026-01-16 2026-02-02 2026-03-02 2026-03-02 2026-04-01 2026-01-05 2027-01-01 2026-01-02")
        check(DateOffset.businessDays(-1), "2026-01-14 2026-01-30 2026-02-26 2026-02-27 2026-03-30 2026-01-02 2026-12-30 2025-12-31")
        check(DateOffset.businessDays(0), "2026-01-15 2026-02-02 2026-02-27 2026-03-02 2026-03-31 2026-01-05 2026-12-31 2026-01-01")
        check(DateOffset.businessDays(3), "2026-01-20 2026-02-04 2026-03-04 2026-03-04 2026-04-03 2026-01-07 2027-01-05 2026-01-06")
        check(DateOffset.businessMonthEnd(), "2026-01-30 2026-02-27 2026-03-31 2026-03-31 2026-04-30 2026-01-30 2027-01-29 2026-01-30")
        check(DateOffset.businessMonthEnd(-1), "2025-12-31 2026-01-30 2026-01-30 2026-02-27 2026-02-27 2025-12-31 2026-11-30 2025-12-31")
        check(DateOffset.businessMonthBegin(), "2026-02-02 2026-02-02 2026-03-02 2026-03-02 2026-04-01 2026-02-02 2027-01-01 2026-02-02")
        val holidays = BusinessCalendar(holidays = setOf(LocalDate(2026, 1, 16), LocalDate(2026, 1, 19)))
        check(DateOffset.businessDays(calendar = holidays), "2026-01-20 2026-02-02 2026-03-02 2026-03-02 2026-04-01 2026-01-05 2027-01-01 2026-01-02")
        check(DateOffset.businessDays(2, holidays), "2026-01-21 2026-02-03 2026-03-03 2026-03-03 2026-04-02 2026-01-06 2027-01-04 2026-01-05")
        // a week of Sunday to Thursday
        val gulf = BusinessCalendar(weekend = setOf(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY))
        assertEquals(LocalDate(2026, 1, 18), DateOffset.businessDays(calendar = gulf).plus(LocalDate(2026, 1, 15)))
    }

    @Test
    fun weeks() {
        check(DateOffset.weeks(weekday = DayOfWeek.SUNDAY), "2026-01-18 2026-02-01 2026-03-01 2026-03-01 2026-04-05 2026-01-04 2027-01-03 2026-01-04")
        check(DateOffset.weeks(-1, DayOfWeek.FRIDAY), "2026-01-09 2026-01-30 2026-02-20 2026-02-27 2026-03-27 2026-01-02 2026-12-25 2025-12-26")
        check(DateOffset.weeks(), "2026-01-22 2026-02-07 2026-03-06 2026-03-07 2026-04-07 2026-01-10 2027-01-07 2026-01-08")
    }

    @Test
    fun rollingAndBeingOnTheOffset() {
        assertEquals(listOf(false, true, false, true, true, false, true, false), dates.map { DateOffset.monthEnd().isOnOffset(it) })
        assertEquals(listOf(true, false, true, false, true, false, true, true), dates.map { DateOffset.businessDays().isOnOffset(it) })
        assertEquals(
            "2026-01-15 2026-02-02 2026-02-27 2026-03-02 2026-03-31 2026-01-05 2026-12-31 2026-01-01".split(" ").map(LocalDate::parse),
            dates.map { DateOffset.businessDays().rollForward(it) },
        )
        assertEquals(
            "2025-12-31 2026-01-31 2026-01-31 2026-02-28 2026-03-31 2025-12-31 2026-12-31 2025-12-31".split(" ").map(LocalDate::parse),
            dates.map { DateOffset.monthEnd().rollBack(it) },
        )
    }

    @Test
    fun ranges() {
        assertEquals(
            listOf("2026-01-31", "2026-02-28", "2026-03-31", "2026-04-30", "2026-05-31").map(LocalDate::parse),
            DateOffset.monthEnd().range(LocalDate(2026, 1, 15), LocalDate(2026, 6, 1)),
        )
        assertEquals(
            listOf("2026-01-02", "2026-01-05", "2026-01-06", "2026-01-07").map(LocalDate::parse),
            DateOffset.businessDays().range(LocalDate(2026, 1, 2), 4),
        )
        assertEquals(
            listOf("2026-02-01", "2026-04-01", "2026-06-01").map(LocalDate::parse),
            DateOffset.parse("2MS").range(LocalDate(2026, 1, 15), LocalDate(2026, 7, 1)),
        )
    }

    @Test
    fun parsesAliases() {
        assertEquals(DateOffset.monthEnd(3), DateOffset.parse("3ME"))
        assertEquals(DateOffset.monthEnd(), DateOffset.parse("M"))
        assertEquals(DateOffset.businessDays(-1), DateOffset.parse("-1B"))
        assertEquals(DateOffset.weeks(weekday = DayOfWeek.SUNDAY), DateOffset.parse("W"))
        assertEquals(DateOffset.weeks(weekday = DayOfWeek.FRIDAY), DateOffset.parse("W-FRI"))
        assertEquals(DateOffset.quarterBegin(), DateOffset.parse("QS"))
        assertEquals(DateOffset.yearEnd(), DateOffset.parse("A"))
        assertEquals(-DateOffset.monthEnd(), DateOffset.monthEnd(-1))
        assertFailsWith<IllegalArgumentException> { DateOffset.parse("fortnight") }
        assertFailsWith<IllegalArgumentException> { DateOffset.parse("ME-FRI") }
        assertFailsWith<IllegalArgumentException> { BusinessCalendar(weekend = DayOfWeek.entries.toSet()) }
    }

    // ---- on data frames

    @Test
    fun columnsOfEveryClassOfDate() {
        val df = columnStoreOf(
            "day" to dataColumnOf(LocalDate::class, listOf(LocalDate(2026, 1, 15), null)),
            "at" to dataColumnOf(LocalDateTime::class, listOf(LocalDateTime.parse("2026-01-31T13:45"), null)),
            "instant" to dataColumnOf(Instant::class, listOf(LocalDateTime.parse("2026-01-31T23:30").toInstant(TimeZone.UTC), null)),
            "tz" to dataColumnOf(DateTimeTz::class, listOf(DateTimeTz(LocalDateTime.parse("2026-01-31T23:30").toInstant(TimeZone.UTC), UtcOffset(hours = 2).asTimeZone()), null)),
        )
        val ends = df.offset("day", DateOffset.monthEnd(), into = "end")
        assertEquals(listOf(LocalDate(2026, 1, 31), null), ends.readValues("end").toList())
        assertEquals(LocalDate::class, ends.getColumnClass("end"))
        assertEquals(listOf(LocalDate(2026, 1, 15), null), ends.readValues("day").toList())
        // the time of day kept, as pandas
        assertEquals(LocalDateTime.parse("2026-02-28T13:45"), df.offset("at", "ME").getValueAt(0, "at"))
        // 23:30 UTC on Jan 31 is Feb 1 in UTC+2: its month ends on Feb 28, at 01:30 in UTC+2
        val plus2 = UtcOffset(hours = 2).asTimeZone()
        assertEquals(LocalDateTime.parse("2026-02-28T01:30").toInstant(plus2), df.offset("instant", "ME", timeZone = plus2).getValueAt(0, "instant"))
        assertEquals(LocalDateTime.parse("2026-02-28T23:30").toInstant(TimeZone.UTC), df.offset("instant", "ME").getValueAt(0, "instant"))
        assertEquals(LocalDateTime.parse("2026-02-28T01:30").toInstant(plus2), (df.offset("tz", "ME").getValueAt(0, "tz") as DateTimeTz).datetime)
    }

    @Test
    fun rollsAndTellsOnDataFrames() {
        val df = columnStoreOf("d" to dataColumnOf(LocalDate::class, dates))
        assertEquals(dates.map { DateOffset.businessDays().rollForward(it) }, df.rollForward("d", DateOffset.businessDays()).readValues("d").toList())
        assertEquals(dates.map { DateOffset.monthEnd().rollBack(it) }, df.rollBack("d", DateOffset.monthEnd()).readValues("d").toList())
        assertEquals(
            listOf(false, true, false, true, true, false, true, false),
            df.isOnOffset("d", DateOffset.monthEnd(), into = "end").readValues("end").toList(),
        )
    }

    @Test
    fun countsBusinessDays() {
        val df = columnStoreOf(
            "from" to dataColumnOf(LocalDate::class, listOf("2026-01-01", "2026-01-15", "2026-03-01", null).map { it?.let(LocalDate::parse) }),
            "to" to dataColumnOf(LocalDate::class, listOf("2026-02-01", "2026-01-10", "2026-03-01", "2026-03-01").map(LocalDate::parse)),
        )
        assertEquals(listOf(22, -4, 0, null), df.businessDaysBetween("from", "to", "days").readValues("days").toList())
        val holidays = BusinessCalendar(holidays = setOf(LocalDate(2026, 1, 1), LocalDate(2026, 1, 6), LocalDate(2026, 1, 10)))
        assertEquals(20, df.businessDaysBetween("from", "to", "days", holidays).getValueAt(0, "days"))
        // as many as the offsets step over, from a business day
        for (n in 0..40) {
            val start = LocalDate(2026, 1, 2)
            assertEquals(n, businessDays(start, DateOffset.businessDays(n, holidays).plus(start), holidays), "$n business days")
        }
    }

    @Test
    fun followsTheChangesOfItsSource() {
        val editable = MutableColumnStoreDataFrame(columnStoreOf("d" to dataColumnOf(LocalDate::class, listOf(LocalDate(2026, 1, 15)))))
        val ends = editable.offset("d", DateOffset.businessMonthEnd(), into = "end").isOnOffset("d", DateOffset.businessDays(), into = "open")
        assertEquals(LocalDate(2026, 1, 30), ends.getValueAt(0, "end"))
        assertEquals(true, ends.getValueAt(0, "open"))
        editable.setValueAt(0, "d", LocalDate(2026, 2, 28))
        assertEquals(LocalDate(2026, 3, 31), ends.getValueAt(0, "end"))
        assertEquals(false, ends.getValueAt(0, "open"))
    }

    @Test
    fun rejectsWhatIsNotADate() {
        val df = columnStoreOf("n" to doubleColumnOf(1.0))
        assertFailsWith<IllegalArgumentException> { df.offset("n", DateOffset.days()) }
        assertFailsWith<IllegalArgumentException> { df.offset("missing", DateOffset.days()) }
        assertFailsWith<IllegalArgumentException> { DateOffset.days(0).range(LocalDate(2026, 1, 1), LocalDate(2026, 2, 1)) }
    }
}
