/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.array

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Times of CF in the standard calendar as cftime (1.6.6) decodes them: Julian before 15 October 1582 (a reference of
 * year 1, as NCEP's reanalyses have, is two days off in the proleptic Gregorian calendar), Gregorian from then on. The
 * milliseconds since 1970 of each, from cftime.date2num(num2date(value, units, "standard"), "milliseconds since
 * 1970-01-01", "standard").
 */
class CfTimeTest {
    @Test
    fun theStandardCalendarIsJulianBefore1582() {
        val cases = listOf(
            Triple("hours since 1-1-1 00:00:0.0", 17067072.0, -694310400000L), // 1948-01-01
            Triple("days since 1500-03-01", 100.0, -14817168000000L),
            Triple("days since 1582-10-15", -1.0, -12219379200000L), // 1582-10-04 (Julian), the day before
            Triple("days since 1582-10-04", 1.0, -12219292800000L), // 1582-10-15
            Triple("days since 1600-01-01", 10.0, -11675232000000L),
        )
        for ((units, value, millis) in cases) {
            for (calendar in listOf(null, "standard", "gregorian")) {
                assertEquals(millis, parseCfTime(units, calendar)!!.epochMillis(value), "$value $units ($calendar)")
            }
        }
        // The proleptic Gregorian calendar: no switch (its 0001-01-01 two days after the Julian one: 1948-01-03)
        assertEquals(-694310400000L + 2 * 86_400_000L, parseCfTime("hours since 1-1-1 00:00:0.0", "proleptic_gregorian")!!.epochMillis(17067072.0))
    }
}
