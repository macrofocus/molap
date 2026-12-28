/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.datetime

import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlin.time.Clock

class DateTimeFlowTest {
    @Test
    fun monthlyFlowTest() = runTest {
        val now = Instant.parse("2025-02-14T09:38:27Z")
        val beginningOfHour = now.toLocalDateTime(TimeZone.UTC).beginningOfHour()
        assertEquals(Instant.parse("2025-02-14T09:00:00Z").toLocalDateTime(TimeZone.UTC), beginningOfHour)

        // We have LINET data for 20220601-20220630
        // We have complete power flow data from 20190101
        // We have incomplete power flow data from 20180101
//        val daysAgo = beginningOfHour.minus(3.days)
        val daysAgo = LocalDateTime.parse("2018-01-01T00:00:00")

//        assertEquals(LocalDateTime.parse("2010-05-29T22:00:00"), daysAgo)

//        val start = Clock.System.now().toLocalDateTime(TimeZone.UTC)
        val flow = monthlyFlow(beginningOfHour, daysAgo)
//        val expected = start.date.minus(DatePeriod(months = 1)).copy(dayOfMonth = 1).atTime(0, 0)

        val first = flow.first()
        val second = flow.drop(1).first()
        val third = flow.drop(2).first()
        val fourth = flow.drop(3).first()
        val fifth = flow.drop(4).first()
        val last = flow.last()
        assertEquals(Pair(LocalDateTime.parse("2025-02-01T00:00:00"), LocalDateTime.parse("2025-02-14T09:00:00")), first)
        assertEquals(Pair(LocalDateTime.parse("2025-01-01T00:00:00"), LocalDateTime.parse("2025-02-01T00:00:00")), second)
        assertEquals(Pair(LocalDateTime.parse("2024-12-01T00:00:00"), LocalDateTime.parse("2025-01-01T00:00:00")), third)
        assertEquals(Pair(LocalDateTime.parse("2024-11-01T00:00:00"), LocalDateTime.parse("2024-12-01T00:00:00")), fourth)
        assertEquals(Pair(LocalDateTime.parse("2024-10-01T00:00:00"), LocalDateTime.parse("2024-11-01T00:00:00")), fifth)
        assertEquals(Pair(LocalDateTime.parse("2018-01-01T00:00:00"), LocalDateTime.parse("2018-02-01T00:00:00")), last)
    }

    @Test
    fun futureHourlyFlowTest() = runTest {
        val now = LocalDateTime.parse("2025-01-13T11:17:44")
        val beginningOfHour = now.beginningOfHour()
        assertEquals(LocalDateTime.parse("2025-01-13T11:00:00"), beginningOfHour)

        val flow = hourlyFlow(beginningOfHour)

        val first = flow.first()
        val second = flow.drop(1).first()

        assertEquals(Pair(LocalDateTime.parse("2025-01-13T11:00:00"), LocalDateTime.parse("2025-01-13T12:00:00")), first)
        assertEquals(Pair(LocalDateTime.parse("2025-01-13T12:00:00"), LocalDateTime.parse("2025-01-13T13:00:00")), second)

    }

    @Test
    fun pastHourlyFlowTest() = runTest {
        val now = LocalDateTime.parse("2025-01-13T11:17:44")
        val beginningOfHour = now.beginningOfHour()
        assertEquals(LocalDateTime.parse("2025-01-13T11:00:00"), beginningOfHour)

        val hoursAgo = LocalDateTime.parse("2024-12-01T00:00:00")

        val flow = hourlyFlow(beginningOfHour, hoursAgo)

        val first = flow.first()
        val second = flow.drop(1).first()
        val last = flow.last()

        assertEquals(Pair(LocalDateTime.parse("2025-01-13T10:00:00"), LocalDateTime.parse("2025-01-13T11:00:00")), first)
        assertEquals(Pair(LocalDateTime.parse("2025-01-13T09:00:00"), LocalDateTime.parse("2025-01-13T10:00:00")), second)
        assertEquals(Pair(LocalDateTime.parse("2024-12-01T00:00:00"), LocalDateTime.parse("2024-12-01T01:00:00")), last)

    }

    /** The next hour of datetimeFlow is after now and at most an hour later (its delay never negative). */
    @Test
    fun nextFullHourIsWithinTheHour() {
        assertEquals(Instant.parse("2025-02-14T10:00:00Z"), nextFullHour(Instant.parse("2025-02-14T09:38:27Z")))
        assertEquals(Instant.parse("2025-02-14T10:00:00Z"), nextFullHour(Instant.parse("2025-02-14T09:00:00Z")))
        val now = Clock.System.now()
        val next = nextFullHour(now)
        assertTrue(next > now && next - now <= 1.hours, "$next after $now")
    }

    @Test
    fun test() = runTest {
        val now = Clock.System.now().toLocalDateTime(TimeZone.UTC)
        val flow = datetimeFlow(now)

        val firstItem = flow.first()

//        assertEquals(now, firstItem)
    }
}
