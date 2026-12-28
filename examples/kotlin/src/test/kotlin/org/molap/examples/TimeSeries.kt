/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import kotlinx.datetime.LocalDate
import org.molap.dataframe.BusinessCalendar
import org.molap.dataframe.DateOffset
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.convert
import org.molap.dataframe.fillNulls
import org.molap.dataframe.forward
import org.molap.dataframe.groupByDynamic
import org.molap.dataframe.sum
import org.molap.dataframe.upsample
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.diff
import org.molap.dataframe.doubleColumnOf
import org.molap.dataframe.ewm
import org.molap.dataframe.groupBy
import org.molap.dataframe.offset
import org.molap.dataframe.resample
import org.molap.dataframe.rolling
import org.molap.dataframe.shift
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days

class TimeSeries {
    // tag::data[]
    val visits = columnStoreOf(
        "day" to dataColumnOf(LocalDate::class, (1..6).map { LocalDate(2026, 3, it) }),
        "visitors" to doubleColumnOf(120.0, 135.0, 128.0, 160.0, 210.0, 190.0),
    )
    // end::data[]

    @Test
    fun dates() {
        // tag::parse-dates[]
        // the CSV reader keeps ISO dates as text: convert them
        val sales = Data.sales().convert("date").with(LocalDate::class) { LocalDate.parse(it as String) }
        // end::parse-dates[]
        assertEquals(LocalDate::class, sales.getColumnClass("date"))
        assertEquals(LocalDate(2026, 1, 5), sales.getValueAt(0, "date"))
    }

    @Test
    fun shiftDiff() {
        // tag::shift-diff[]
        val changes = visits
            .shift("visitors", into = "previous")        // the value of the row before (null for the first)
            .diff("visitors", into = "change")           // the difference with it
        // end::shift-diff[]
        assertEquals(listOf(null, 120.0, 135.0, 128.0, 160.0, 210.0), changes.valuesOf("previous"))
        assertEquals(listOf(null, 15.0, -7.0, 32.0, 50.0, -20.0), changes.valuesOf("change"))
    }

    @Test
    fun rollingWindows() {
        // tag::rolling[]
        val smoothed = visits.rolling(3).mean("visitors", into = "3-day mean")
        val upTo3 = visits.rolling(3, minPeriods = 1).max("visitors", into = "3-day max")
        // end::rolling[]
        assertEquals(listOf(null, null, 127.66666666666667, 141.0, 166.0, 186.66666666666666), smoothed.valuesOf("3-day mean"))
        assertEquals(listOf(120.0, 135.0, 135.0, 160.0, 210.0, 210.0), upTo3.valuesOf("3-day max"))
    }

    @Test
    fun exponential() {
        // tag::ewm[]
        val trend = visits.ewm(span = 3.0).mean("visitors", into = "trend")
        // end::ewm[]
        assertEquals(120.0, trend.valuesOf("trend").first())
        assertEquals(6, trend.rowCount)
    }

    @Test
    fun resampling() {
        // tag::resample[]
        val sales = Data.sales().convert("date").with(LocalDate::class) { LocalDate.parse(it as String) }

        val monthly = sales.resample("date", "MS").sum("units")         // a row per month, labelled by its start
        val weekly = sales.resample("date", "W").aggregate {            // every week, the empty ones too
            sum("units")
            count("orders")
        }
        // end::resample[]
        assertEquals(listOf(LocalDate(2026, 1, 1), LocalDate(2026, 2, 1)), monthly.valuesOf("date"))
        assertEquals(listOf(38.0, 17.0), monthly.valuesOf("units").map { (it as Number).toDouble() })
        assertEquals(6, weekly.rowCount)
    }

    @Test
    fun withinGroups() {
        // tag::group-windows[]
        val sales = Data.sales()
        val running = sales.groupBy("city").cumSum("units", into = "units so far")
        val previous = sales.groupBy("city").shift("units", into = "previous order")
        // end::group-windows[]
        assertEquals(listOf(3, 10, 15), running.filterCity("Zurich", "units so far"))
        assertEquals(listOf(null, 3, 7), previous.filterCity("Zurich", "previous order"))
    }

    private fun org.molap.dataframe.DataFrame<*, String, *>.filterCity(city: String, column: String): List<Int?> {
        @Suppress("UNCHECKED_CAST")
        val df = this as org.molap.dataframe.DataFrame<Any?, String, Any?>
        return df.rows().filter { df.getValueAt(it, "city") == city }.map { (df.getValueAt(it, column) as Number?)?.toInt() }
    }

    @Test
    fun offsets() {
        // tag::offsets[]
        val due = visits
            .offset("day", DateOffset.monthEnd(), into = "month end")            // 2026-03-31
            .offset("day", DateOffset.businessDays(3), into = "in 3 business days")
            .offset("day", "QS", into = "next quarter")                        // pandas' aliases too

        val easter = BusinessCalendar(holidays = setOf(LocalDate(2026, 4, 3), LocalDate(2026, 4, 6)))
        val after = DateOffset.businessDays(1, easter).plus(LocalDate(2026, 4, 2))   // 2026-04-07
        // end::offsets[]
        assertEquals(LocalDate(2026, 3, 31), due.getValueAt(0, "month end"))
        assertEquals(LocalDate(2026, 3, 4), due.getValueAt(0, "in 3 business days"))
        assertEquals(LocalDate(2026, 4, 1), due.getValueAt(0, "next quarter"))
        assertEquals(LocalDate(2026, 4, 7), after)
    }

    @Test
    fun timeWindows() {
        // tag::rolling-time[]
        val sales = Data.sales().convert("date").with(LocalDate::class) { LocalDate.parse(it as String) }
        // the units of the 14 days up to each sale, the sales of the same day included
        val fortnight = sales.rolling("date", 14.days).sum("units", into = "units in 14 days")
        // date       | units | units in 14 days
        // 2026-01-05 | 3     | 13.0
        // 2026-01-05 | 10    | 13.0
        // 2026-01-12 | 7     | 24.0
        // end::rolling-time[]
        assertEquals(listOf(13.0, 13.0, 24.0), fortnight.valuesOf("units in 14 days").take(3).map { (it as Number).toDouble() })
    }

    @Test
    fun dynamicGroups() {
        val sales = Data.sales().convert("date").with(LocalDate::class) { LocalDate.parse(it as String) }
        // tag::group-by-dynamic[]
        // windows of two weeks, one starting every week
        val windows = sales.groupByDynamic("date", every = "1w", period = "2w").aggregate {
            sum("units")
            count("orders")
        }
        // date       | units | orders
        // 2026-01-05 | 24    | 4
        // 2026-01-12 | 18    | 4
        // …
        // end::group-by-dynamic[]
        assertEquals(LocalDate(2026, 1, 5), windows.valuesOf("date").first())
        assertEquals(listOf(24, 18, 14, 18, 17, 6), windows.valuesOf("units").map { (it as Number).toInt() })
        assertEquals(4, (windows.valuesOf("orders").first() as Number).toInt())
    }

    @Test
    fun upsampling() {
        val sales = Data.sales().convert("date").with(LocalDate::class) { LocalDate.parse(it as String) }
        // tag::upsample[]
        val weekly = sales.groupBy("date").sum("units")      // a row per Monday
        val daily = weekly
            .upsample("date", "1d")                          // a row per day, null units between the Mondays
            .fillNulls("units").forward()                    // the last week's units carried forward
        // end::upsample[]
        assertEquals(36, daily.rowCount)
        assertEquals(LocalDate(2026, 1, 6), daily.getValueAt(1, "date"))
        assertEquals(13, (daily.getValueAt(1, "units") as Number).toInt())
    }
}
