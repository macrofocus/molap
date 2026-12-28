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
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** Windows of time: rolling by a duration, groupByDynamic and upsample, the results those of Polars 2.2. */
class DynamicTest {
    private fun at(hour: Int, minute: Int = 0) = LocalDateTime(2024, 1, 1, hour, minute)

    private fun times() = columnStoreOf(
        "t" to dataColumnOf(LocalDateTime::class, listOf(at(0), at(1), at(1, 30), at(3), at(3), at(5))),
        "v" to doubleColumnOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0),
    )

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    @Test
    fun rollingByTime() {
        val df = times()
        assertEquals(listOf<Any?>(1.0, 3.0, 6.0, 12.0, 12.0, 6.0), values(df.rolling("t", 2.hours).sum("v", into = "s"), "s"))
        assertEquals(listOf<Any?>(0.0, 1.0, 3.0, 5.0, 5.0, 9.0), values(df.rolling("t", 2.hours, Closed.LEFT, minPeriods = 0).sum("v"), "v"))
        assertEquals(listOf<Any?>(null, 1.0, 3.0, 5.0, 5.0, 9.0), values(df.rolling("t", 2.hours, Closed.LEFT).sum("v"), "v"))
        assertEquals(listOf<Any?>(1.0, 3.0, 6.0, 14.0, 14.0, 15.0), values(df.rolling("t", 2.hours, Closed.BOTH).sum("v"), "v"))
        assertEquals(listOf<Any?>(0.0, 1.0, 3.0, 3.0, 3.0, 0.0), values(df.rolling("t", 2.hours, Closed.NONE, minPeriods = 0).sum("v"), "v"))
        assertEquals(listOf<Any?>(5.0, 12.0, 9.0, 6.0, 6.0, 0.0), values(df.rolling("t", 2.hours, offset = 0.hours, minPeriods = 0).sum("v"), "v"))
        assertEquals(listOf<Any?>(1.0, 2.0, 3.0, 3.0, 3.0, 1.0), values(df.rolling("t", 2.hours).count("v"), "v"))
        assertEquals(listOf<Any?>(1.0, 2.0, 3.0, 5.0, 5.0, 6.0), values(df.rolling("t", 2.hours).max("v"), "v"))
        assertEquals(listOf<Any?>(1.0, 1.0, 1.0, 2.0, 2.0, 4.0), values(df.rolling("t", 2.hours, Closed.BOTH).min("v"), "v"))
        assertEquals(listOf<Any?>(1.0, 1.5, 2.0, 4.0, 4.0, 6.0), values(df.rolling("t", 2.hours).mean("v"), "v"))
        assertEquals(listOf<Any?>(1.0, 1.5, 2.0, 4.0, 4.0, 6.0), values(df.rolling("t", 2.hours).median("v"), "v"))
        // instants, in any order of the rows
        val instants = columnStoreOf(
            "t" to dataColumnOf(Instant::class, listOf(at(5), at(0), at(3), at(1, 30), at(3), at(1)).map { it.toInstant(TimeZone.UTC) }),
            "v" to doubleColumnOf(6.0, 1.0, 4.0, 3.0, 5.0, 2.0),
        )
        assertEquals(listOf<Any?>(6.0, 1.0, 12.0, 6.0, 12.0, 3.0), values(instants.rolling("t", 2.hours).sum("v"), "v"))
        // within groups
        val groups = columnStoreOf(
            "t" to dataColumnOf(LocalDateTime::class, listOf(at(0), at(1), at(0), at(2))),
            "g" to dataColumnOf("a", "a", "b", "b"),
            "v" to doubleColumnOf(1.0, 2.0, 3.0, 4.0),
        )
        assertEquals(listOf<Any?>(1.0, 3.0, 3.0, 4.0), values(groups.groupBy("g").rolling("t", 2.hours).sum("v"), "v"))
    }

    @Test
    fun dynamicGroups() {
        val df = times()
        val two = df.groupByDynamic("t", Frequency.hours(2)).sum("v")
        assertEquals(listOf<Any?>(at(0), at(2), at(4)), values(two, "t"))
        assertEquals(listOf<Any?>(6.0, 9.0, 6.0), values(two, "v"))
        val overlapping = df.groupByDynamic("t", Frequency.hours(1), Frequency.hours(2)).aggregate { sum("v"); first("t", into = "first"); count("n") }
        assertEquals((0..5).map { at(it) }, values(overlapping, "t"))
        assertEquals(listOf<Any?>(6.0, 5.0, 9.0, 9.0, 6.0, 6.0), values(overlapping, "v"))
        assertEquals(listOf<Any?>(at(0), at(1), at(3), at(3), at(5), at(5)), values(overlapping, "first"))
        assertEquals(listOf<Any?>(3, 2, 2, 2, 1, 1), values(overlapping, "n"))
        val right = df.groupByDynamic("t", "2h", offset = 30.minutes, closed = Closed.RIGHT, label = WindowLabel.RIGHT).sum("v")
        assertEquals(listOf<Any?>(at(0, 30), at(2, 30), at(4, 30), at(6, 30)), values(right, "t"))
        assertEquals(listOf<Any?>(1.0, 5.0, 9.0, 6.0), values(right, "v"))
        val points = df.groupByDynamic("t", Frequency.hours(2), label = WindowLabel.DATAPOINT).sum("v")
        assertEquals(listOf<Any?>(at(0), at(3), at(5)), values(points, "t"))
        // dates by months and weeks, empty windows left out
        val dates = columnStoreOf(
            "d" to dataColumnOf(LocalDate::class, listOf(LocalDate(2024, 1, 31), LocalDate(2024, 3, 15), LocalDate(2024, 4, 1))),
            "v" to intColumnOf(1, 2, 3),
        )
        val months = dates.groupByDynamic("d", "1mo").sum("v")
        assertEquals(listOf<Any?>(LocalDate(2024, 1, 1), LocalDate(2024, 3, 1), LocalDate(2024, 4, 1)), values(months, "d"))
        assertEquals(listOf<Any?>(1L, 2L, 3L), values(months, "v"))
        assertEquals(listOf<Any?>(LocalDate(2024, 1, 29), LocalDate(2024, 3, 11), LocalDate(2024, 4, 1)), values(dates.groupByDynamic("d", "1w").sum("v"), "d"))
        // by groups, each from its own times
        val groups = columnStoreOf(
            "t" to dataColumnOf(LocalDateTime::class, listOf(at(0), at(1), at(0), at(2))),
            "g" to dataColumnOf("a", "a", "b", "b"),
            "v" to doubleColumnOf(1.0, 2.0, 3.0, 4.0),
        )
        val byGroup = groups.groupByDynamic("t", Frequency.hours(1), by = listOf("g")).sum("v")
        assertEquals(listOf("g", "t", "v"), byGroup.columns().toList())
        assertEquals(listOf<Any?>("a", "a", "b", "b"), values(byGroup, "g"))
        assertEquals(listOf<Any?>(at(0), at(1), at(0), at(2)), values(byGroup, "t"))
        assertEquals(listOf<Any?>(1.0, 2.0, 3.0, 4.0), values(byGroup, "v"))
        // a change of the source followed
        val source = MutableColumnStoreDataFrame(times())
        val sums = source.groupByDynamic("t", Frequency.hours(2)).sum("v")
        source.setValueAt(0, "v", 10.0)
        assertEquals(listOf<Any?>(15.0, 9.0, 6.0), values(sums, "v"))
        assertEquals(0, columnStoreOf("t" to dataColumnOf(LocalDateTime::class, emptyList()), "v" to DoubleColumn(DoubleArray(0))).groupByDynamic("t", "1h").sum("v").rowCount)
    }

    @Test
    fun upsampling() {
        fun day(month: Int, day: Int) = LocalDateTime(2024, month, day, 0, 0)
        val df = columnStoreOf(
            "t" to dataColumnOf(LocalDateTime::class, listOf(day(1, 31), day(3, 31), day(4, 15))),
            "g" to dataColumnOf("a", "a", "b"),
            "v" to intColumnOf(1, 2, 3),
        )
        val up = df.upsample("t", "1mo")
        assertEquals(listOf<Any?>(day(1, 31), day(2, 29), day(3, 31)), values(up, "t"))
        assertEquals(listOf<Any?>("a", null, "a"), values(up, "g"))
        assertEquals(listOf<Any?>(1, null, 2), values(up, "v"))
        val byGroup = df.upsample("t", Frequency.months(1), by = listOf("g"))
        assertEquals(listOf<Any?>(day(1, 31), day(2, 29), day(3, 31), day(4, 15)), values(byGroup, "t"))
        assertEquals(listOf<Any?>("a", "a", "a", "b"), values(byGroup, "g"))
        assertEquals(listOf<Any?>(1, null, 2, 3), values(byGroup, "v"))
        // then filled forward
        assertEquals(listOf<Any?>(1, 1, 2, 3), values(byGroup.fillNulls("v").forward(), "v"))
        // days, in any order of the rows
        val days = columnStoreOf(
            "d" to dataColumnOf(LocalDate::class, listOf(LocalDate(2024, 1, 4), LocalDate(2024, 1, 1))),
            "v" to doubleColumnOf(4.0, 1.0),
        )
        val daily = days.upsample("d", "1d")
        assertEquals((1..4).map { LocalDate(2024, 1, it) }, values(daily, "d"))
        assertEquals(listOf<Any?>(1.0, null, null, 4.0), values(daily, "v"))
        assertEquals(listOf<Any?>(1.0, 2.0, 3.0, 4.0), values(daily.interpolate("v", by = "d"), "v"))
    }
}
