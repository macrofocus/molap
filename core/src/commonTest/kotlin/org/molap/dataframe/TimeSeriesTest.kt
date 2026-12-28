/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import org.molap.datetime.DateTimeTz
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** resample and ewm, of a data frame and within groups: the values expected are those of pandas 3.1. */
class TimeSeriesTest {
    private val n: Double? = null

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    private fun assertClose(expected: List<Double?>, actual: List<Any?>) {
        assertEquals(expected.size, actual.size, "sizes of $actual")
        for (i in expected.indices) {
            val e = expected[i]
            val a = actual[i]
            if (e == null) assertNull(a, "row $i of $actual") else assertEquals(e, (a as Number).toDouble(), 1e-9, "row $i of $actual")
        }
    }

    private fun at(text: String) = LocalDateTime.parse(text)

    private fun sales() = columnStoreOf(
        "date" to dataColumnOf(LocalDateTime::class, listOf("2026-01-01T00:10", "2026-01-01T00:50", "2026-01-01T03:05", "2026-01-02T10:00", "2026-01-09T08:00", "2026-02-15T00:00").map(::at)),
        "sales" to doubleColumnOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0),
        "qty" to dataColumnOf(Int::class, listOf(1, 1, 2, 2, 3, 3)),
    )

    // ---- resample

    @Test
    fun hourlyBinsWithTheEmptyOnes() {
        val r = sales().resample("date", "h").aggregate { sum("sales"); sum("qty"); count("n"); mean("sales", into = "avg") }
        assertEquals(1081, r.rowCount)
        assertEquals(listOf("date", "sales", "qty", "n", "avg"), r.columns().toList())
        assertEquals(listOf("2026-01-01T00:00", "2026-01-01T01:00", "2026-01-01T02:00", "2026-01-01T03:00", "2026-01-01T04:00").map(::at), values(r, "date").take(5))
        assertClose(listOf(3.0, 0.0, 0.0, 3.0, 0.0), values(r, "sales").take(5))
        assertClose(listOf(2.0, 0.0, 0.0, 2.0, 0.0), values(r, "qty").take(5))
        assertClose(listOf(2.0, 0.0, 0.0, 1.0, 0.0), values(r, "n").take(5))
        assertClose(listOf(1.5, n, n, 3.0, n), values(r, "avg").take(5))
        assertEquals(LocalDateTime::class, r.getColumnClass("date"))
    }

    @Test
    fun calendarBins() {
        val df = sales()
        val daily = df.resample("date", Frequency.days(1)).sum("sales")
        assertEquals(46, daily.rowCount)
        assertClose(listOf(6.0, 4.0, 0.0), values(daily, "sales").take(3))
        val monthly = df.resample("date", "MS").aggregate { sum("sales", into = "sum"); mean("sales", into = "mean") }
        assertEquals(listOf(at("2026-01-01T00:00"), at("2026-02-01T00:00")), values(monthly, "date"))
        assertClose(listOf(15.0, 6.0), values(monthly, "sum"))
        assertClose(listOf(3.0, 6.0), values(monthly, "mean"))
        val weekly = df.resample("date", "W").sum("sales")
        assertEquals(listOf("2025-12-29", "2026-01-05", "2026-01-12", "2026-01-19", "2026-01-26", "2026-02-02", "2026-02-09").map { at("${it}T00:00") }, values(weekly, "date"))
        assertClose(listOf(10.0, 5.0, 0.0, 0.0, 0.0, 0.0, 6.0), values(weekly, "sales"))
        val quarterly = df.resample("date", "QS").sum("sales")
        assertEquals(listOf(at("2026-01-01T00:00")), values(quarterly, "date"))
        assertClose(listOf(21.0), values(quarterly, "sales"))
        assertEquals(4, df.resample("date", "D", fillEmpty = false).sum("sales").rowCount)
    }

    @Test
    fun binsOfEveryClassOfTime() {
        val dates = columnStoreOf(
            "day" to dataColumnOf(LocalDate::class, listOf(LocalDate(2026, 3, 30), LocalDate(2026, 4, 2), null, LocalDate(2026, 5, 20))),
            "v" to doubleColumnOf(1.0, 2.0, 3.0, 4.0),
        )
        val monthly = dates.resample("day", "MS").sum("v")
        assertEquals(listOf(LocalDate(2026, 3, 1), LocalDate(2026, 4, 1), LocalDate(2026, 5, 1)), values(monthly, "day"))
        assertClose(listOf(1.0, 2.0, 4.0), values(monthly, "v"))
        assertFailsWith<IllegalArgumentException> { dates.resample("day", "h") }

        // a fixed offset, known on every platform without a database of time zones (Zurich in summer)
        val zurich = UtcOffset(hours = 2).asTimeZone()
        val instants = columnStoreOf(
            "t" to dataColumnOf(Instant::class, listOf(at("2026-06-01T23:30").toInstant(TimeZone.UTC), at("2026-06-02T08:00").toInstant(TimeZone.UTC))),
            "v" to doubleColumnOf(1.0, 2.0),
        )
        // 23:30 UTC is already the 2nd of June in Zurich
        assertEquals(1, instants.resample("t", "D", timeZone = zurich).sum("v").rowCount)
        assertEquals(listOf(at("2026-06-02T00:00").toInstant(zurich)), values(instants.resample("t", "D", timeZone = zurich).sum("v"), "t"))
        assertEquals(2, instants.resample("t", "D").sum("v").rowCount)

        val tz = columnStoreOf("t" to dataColumnOf(DateTimeTz::class, listOf(DateTimeTz(at("2026-06-01T23:30").toInstant(TimeZone.UTC), TimeZone.UTC))), "v" to doubleColumnOf(1.0))
        assertEquals(DateTimeTz(at("2026-06-01T00:00").toInstant(TimeZone.UTC), TimeZone.UTC), values(tz.resample("t", "D").sum("v"), "t").single())
    }

    /** The bins from the milliseconds of the local times are those from their dates and times, before 1970 too. */
    @Test
    fun binsByMillis() {
        val random = kotlin.random.Random(7)
        val frequencies = listOf("ms", "15s", "min", "15min", "h", "2h", "D", "3D", "W", "2W").map { Frequency.parse(it) }
        for (offset in listOf(UtcOffset(hours = 0), UtcOffset(hours = 1), UtcOffset(hours = -5, minutes = -30), UtcOffset(hours = 14))) {
            val zone = offset.asTimeZone()
            repeat(500) {
                val t = Instant.fromEpochMilliseconds(random.nextLong(-3_000_000_000_000L, 3_000_000_000_000L))
                val local = t.toEpochMilliseconds() + offset.totalSeconds * 1000L
                for (f in frequencies) {
                    assertEquals(f.bin(t.toLocalDateTime(zone)), f.binOfMillis(local), "$t in $zone by $f")
                }
            }
        }
        // a resample through either: the same bins
        val times = List(1000) { Instant.fromEpochMilliseconds(random.nextLong(-1_000_000_000_000L, 1_000_000_000_000L)) }
        val df = columnStoreOf("t" to dataColumnOf(Instant::class, times), "v" to doubleColumnOf(*DoubleArray(times.size) { 1.0 }))
        val zone = UtcOffset(hours = 3).asTimeZone()
        val counts = df.resample("t", "2h", timeZone = zone, fillEmpty = false).count("n")
        val expected = times.groupingBy { Frequency.hours(2).bin(it.toLocalDateTime(zone)) }.eachCount().entries.sortedBy { it.key }.map { it.value }
        assertEquals(expected, values(counts, "n").map { (it as Number).toInt() })
    }

    @Test
    fun binsWithinGroups() {
        val df = columnStoreOf(
            "shop" to dataColumnOf("b", "a", "b", "a", "b"),
            "date" to dataColumnOf(LocalDate::class, listOf(LocalDate(2026, 1, 1), LocalDate(2026, 1, 2), LocalDate(2026, 1, 3), LocalDate(2026, 1, 4), LocalDate(2026, 1, 1))),
            "v" to doubleColumnOf(1.0, 2.0, 3.0, 4.0, 5.0),
        )
        val r = df.groupBy("shop").resample("date", "D").sum("v")
        assertEquals(listOf("shop", "date", "v"), r.columns().toList())
        assertEquals(listOf("a", "a", "a", "b", "b", "b"), values(r, "shop"))
        assertEquals(listOf(2, 3, 4, 1, 2, 3).map { LocalDate(2026, 1, it) }, values(r, "date"))
        assertClose(listOf(2.0, 0.0, 4.0, 6.0, 0.0, 3.0), values(r, "v"))
    }

    @Test
    fun resamplesAgainAfterAChange() {
        val editable = MutableColumnStoreDataFrame(sales())
        val monthly = editable.resample("date", "MS").sum("sales")
        assertClose(listOf(15.0, 6.0), values(monthly, "sales"))
        editable.setValueAt(5, "date", at("2026-04-01T00:00"))
        assertEquals(4, monthly.rowCount)
        assertClose(listOf(15.0, 0.0, 0.0, 6.0), values(monthly, "sales"))
    }

    @Test
    fun parsesFrequencies() {
        assertEquals(Frequency.minutes(15), Frequency.parse("15min"))
        assertEquals(Frequency.hours(2), Frequency.parse("2h"))
        assertEquals(Frequency.months(3), Frequency.parse("3MS"))
        assertEquals(Frequency.years(1), Frequency.parse("YS"))
        assertFailsWith<IllegalArgumentException> { Frequency.parse("fortnight") }
        assertFailsWith<IllegalArgumentException> { Frequency.days(0) }
        assertFailsWith<IllegalArgumentException> { sales().resample("sales", "D") }
    }

    // ---- ewm

    private fun series() = columnStoreOf("v" to dataColumnOf(Double::class, listOf(3.0, 1.0, null, 4.0, 1.0, 5.0, 9.0, 2.0)))

    @Test
    fun weightedMeans() {
        val df = series()
        assertClose(
            listOf(3.0, 1.6666666666666667, 1.6666666666666667, 3.3636363636363638, 1.962962962962963, 3.610169491525424, 6.414634146341464, 4.163346613545817),
            values(df.ewm(span = 3.0).mean("v"), "v"),
        )
        assertClose(
            listOf(3.0, 2.4, 2.4, 3.007594936708861, 2.4053164556962026, 3.183721518987342, 4.928605063291139, 4.050023544303797),
            values(df.ewm(alpha = 0.3, adjust = false).mean("v"), "v"),
        )
        assertClose(
            listOf(3.0, 1.6666666666666667, 1.6666666666666667, 3.0, 1.9333333333333333, 3.5161290322580645, 6.301587301587301, 4.133858267716535),
            values(df.ewm(com = 1.0, ignoreNulls = true).mean("v"), "v"),
        )
        assertClose(
            listOf(n, n, n, 3.0, 2.1344464995648975, 3.2224040823586697, 5.2408227186244405, 4.169139279088459),
            values(df.ewm(halfLife = 2.0, minPeriods = 3).mean("v", into = "m"), "m"),
        )
        val lead = columnStoreOf("v" to dataColumnOf(Double::class, listOf(null, 2.0, 4.0)))
        assertClose(listOf(n, 2.0, 3.3333333333333335), values(lead.ewm(alpha = 0.5).mean("v"), "v"))
        assertClose(listOf(n, n, 2.0), values(lead.ewm(alpha = 0.5).variance("v"), "v"))
    }

    @Test
    fun weightedVariances() {
        val df = series()
        assertClose(
            listOf(n, 2.0, 2.0, 3.076923076923077, 3.405940594059406, 5.148217636022513, 13.690210656753406, 14.0235111240649),
            values(df.ewm(span = 3.0).variance("v"), "v"),
        )
        assertClose(
            listOf(0.0, 0.9428090415820634, 0.9428090415820634, 1.1499191491521379, 1.3738694067401043, 1.7757018106723788, 2.96024287420495, 3.027301264097128),
            values(df.ewm(alpha = 0.5).std("v", bias = true), "v"),
        )
        assertClose(
            listOf(n, 2.0, 2.0, 1.7766195085629188, 2.237234604502977, 3.2879351097894465, 11.102639994379723, 9.87898780238929),
            values(df.ewm(alpha = 0.3, adjust = false).variance("v"), "v"),
        )
    }

    @Test
    fun weightedWithinGroups() {
        val df = columnStoreOf("k" to dataColumnOf("x", "y", "x", "x", "y", "x"), "v" to dataColumnOf(Double::class, listOf(1.0, 2.0, 3.0, null, 4.0, 5.0)))
        assertClose(
            listOf(1.0, 2.0, 2.3333333333333335, 2.3333333333333335, 3.3333333333333335, 4.2727272727272725),
            values(df.groupBy("k").ewm(alpha = 0.5).mean("v"), "v"),
        )
    }

    @Test
    fun rejectsWrongDecays() {
        val df = series()
        assertFailsWith<IllegalArgumentException> { df.ewm() }
        assertFailsWith<IllegalArgumentException> { df.ewm(alpha = 0.5, span = 3.0) }
        assertFailsWith<IllegalArgumentException> { df.ewm(alpha = 1.5) }
        assertFailsWith<IllegalArgumentException> { df.ewm(span = 0.5) }
        assertFailsWith<IllegalArgumentException> { df.ewm(alpha = 0.5).mean("missing") }
    }
}
