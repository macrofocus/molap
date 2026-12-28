/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * A resample of first, last, lowest, highest and summed values, aggregated in one pass by series and bin (partial rows
 * in chunks, then aggregated again), gives what the general grouping gives (which a count among the aggregations asks
 * for): series of very different sizes (a null one too), times in order within each series or not (a few null),
 * numbers of doubles, ints and longs with nulls, and NaN or not (with NaN, the general grouping); bins of hours, of 90
 * minutes and of days, in UTC and in a time zone of another offset (the starts of the bins from their milliseconds);
 * in chunks (forced) and not.
 */
class ResamplePartialsTest {
    private val random = Random(31)

    @AfterTest
    fun reset() {
        ParallelGroups.forced = false
    }

    private fun frame(n: Int, ordered: Boolean, nan: Boolean): ColumnStoreDataFrame<Int, String> {
        val minutes = List(n) { random.nextLong(0, 20 * 60) }.let { if (ordered) it.sorted() else it }
        return columnStoreOf(
            "id" to dataColumnOf(String::class, List(n) { if (random.nextInt(50) == 0) null else "s${(random.nextDouble().let { it * it } * 6).toInt()}" }),
            "time" to dataColumnOf(Instant::class, minutes.map { if (random.nextInt(80) == 0) null else Instant.fromEpochMilliseconds(it * 60_000 + 7) }),
            "price" to dataColumnOf(Double::class, List(n) {
                when (random.nextInt(40)) {
                    0 -> null
                    1 -> if (nan) Double.NaN else null
                    else -> random.nextInt(-50, 50) / 4.0
                }
            }),
            "qty" to dataColumnOf(Int::class, List(n) { if (random.nextInt(30) == 0) null else random.nextInt(-100, 100) }),
            "big" to dataColumnOf(Long::class, List(n) { if (random.nextInt(30) == 0) null else random.nextLong() / 4 }),
        )
    }

    private fun GroupAggregations<String>.all() {
        first("price", into = "open"); max("price", into = "high"); min("price", into = "low"); last("price", into = "close")
        sum("price", into = "turnover"); sum("qty", into = "volume"); min("qty", into = "fewest"); max("big", into = "most")
        sum("big", into = "total"); first("id", into = "series"); last("qty", into = "lastQty")
    }

    @Test
    fun asTheGeneralGrouping() {
        val names = listOf("id", "time", "open", "high", "low", "close", "turnover", "volume", "fewest", "most", "total", "series", "lastQty")
        val zones = listOf(TimeZone.UTC, UtcOffset(hours = 5, minutes = 30).asTimeZone())
        for (n in listOf(1, 40, 3_000)) for (ordered in listOf(true, false)) for (fill in listOf(false, true)) for (nan in listOf(false, true))
            for (zone in zones) for (frequency in listOf(Frequency.hours(1), Frequency.minutes(90), Frequency.days(1))) {
            val df = frame(n, ordered, nan)
            for (forced in listOf(false, true)) {
                ParallelGroups.forced = forced
                val partial = df.groupBy("id").resample("time", frequency, zone, fillEmpty = fill).aggregate { all() }
                val general = df.groupBy("id").resample("time", frequency, zone, fillEmpty = fill).aggregate { all(); count("rows") }
                assertEquals(general.rowCount, partial.rowCount, "$n rows, ordered $ordered, forced $forced")
                for (name in names) {
                    assertEquals(general.getColumnClass(name), partial.getColumnClass(name), "$name, $n rows")
                    val expected = general.readValues(name).toList()
                    val actual = partial.readValues(name).toList()
                    for (i in expected.indices) {
                        val e = expected[i]
                        val a = actual[i]
                        if (e is Double && a is Double && !e.isNaN()) assertEquals(e, a, 1e-9, "$name row $i, $n rows, ordered $ordered, NaN $nan, $zone, $frequency, forced $forced")
                        else assertEquals(e, a, "$name row $i, $n rows, ordered $ordered, $zone, $frequency, forced $forced")
                    }
                }
            }
        }
    }
}
