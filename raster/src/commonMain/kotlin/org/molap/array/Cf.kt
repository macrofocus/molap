/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.array

// The conventions of CF (Climate and Forecast) shared by the formats that follow them: Zarr written by xarray, and
// later NetCDF.

/**
 * A time of CF: a number of [millisPerUnit] since a reference. In the calendars of real days (standard, proleptic
 * Gregorian, Julian), [reference] is the instant of the reference in milliseconds since 1970; in the calendars of
 * models whose years all have the same days ([fixed]: noleap, all_leap, 360_day), it is the milliseconds of the
 * reference since the start of year 0 of that calendar, and an instant is the date of the same year, month and day
 * (the 29 and 30 February of 360_day as the last day of February).
 *
 * @author Luc Girardin
 */
internal class CfTime(val millisPerUnit: Double, val reference: Long, private val fixed: IntArray? = null) {
    private val yearDays = fixed?.sum() ?: 0
    private val firstDays = fixed?.runningFold(0) { a, b -> a + b }

    /** The milliseconds since 1970 of [value]. */
    fun epochMillis(value: Double): Long {
        val millis = reference + kotlin.math.round(value * millisPerUnit).toLong()
        val months = fixed ?: return millis
        val day = millis.floorDiv(DAY)
        val year = day.floorDiv(yearDays.toLong())
        val dayOfYear = (day - year * yearDays).toInt()
        val month = (0 until 12).last { firstDays!![it] <= dayOfYear }
        val dayOfMonth = minOf(dayOfYear - firstDays!![month] + 1, gregorianDays(year, month + 1))
        return daysFromCivil(year, month + 1, dayOfMonth) * DAY + millis.mod(DAY)
    }

    private fun gregorianDays(year: Long, month: Int): Int = when (month) {
        2 -> if (year % 4 == 0L && (year % 100 != 0L || year % 400 == 0L)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    companion object {
        const val DAY = 86_400_000L
        val NOLEAP = intArrayOf(31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
        val ALL_LEAP = intArrayOf(31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
        val DAY_360 = IntArray(12) { 30 }
    }
}

/**
 * "hours since 2024-01-01 00:00:00" in a calendar of CF: the standard one (the default; also "gregorian": Julian
 * before 15 October 1582, Gregorian from then on, as cftime and xarray take it), the proleptic Gregorian and the Julian
 * ones, and those of models (noleap or 365_day, all_leap or 366_day, 360_day); null for other units or calendars.
 */
internal fun parseCfTime(units: String?, calendar: String?): CfTime? {
    if (units == null) return null
    val kind = calendar?.lowercase()?.trim() ?: "standard"
    val fixed = when (kind) {
        "standard", "gregorian", "proleptic_gregorian", "julian" -> null
        "noleap", "365_day" -> CfTime.NOLEAP
        "all_leap", "366_day" -> CfTime.ALL_LEAP
        "360_day" -> CfTime.DAY_360
        else -> return null
    }
    val match = Regex("""^\s*(\w+)\s+since\s+(.+)$""", RegexOption.IGNORE_CASE).find(units) ?: return null
    val millis = when (match.groupValues[1].lowercase()) {
        "days", "day", "d" -> 86_400_000.0
        "hours", "hour", "hrs", "hr", "h" -> 3_600_000.0
        "minutes", "minute", "mins", "min" -> 60_000.0
        "seconds", "second", "secs", "sec", "s" -> 1_000.0
        "milliseconds", "millisecond", "msecs", "msec", "ms" -> 1.0
        "microseconds", "microsecond", "us" -> 0.001
        "nanoseconds", "nanosecond", "ns" -> 0.000001
        "weeks", "week" -> 604_800_000.0
        else -> return null
    }
    val date = Regex("""^(-?\d+)-(\d{1,2})-(\d{1,2})(?:[ T](\d{1,2}):(\d{1,2})(?::(\d{1,2})(?:\.(\d+))?)?)?\s*(Z|UTC|GMT|[+-]\d{1,2}(?::?\d{2})?)?""")
        .find(match.groupValues[2].trim()) ?: return null
    val g = date.groupValues
    val year = g[1].toLong()
    val month = g[2].toInt()
    val day = g[3].toInt()
    if (month !in 1..12) return null
    // The standard calendar of CF is mixed, as cftime's: Julian before 15 October 1582, Gregorian from then on
    val julian = kind == "julian" || ((kind == "standard" || kind == "gregorian") && (year < 1582 || (year == 1582L && (month < 10 || (month == 10 && day < 15)))))
    val days = when {
        fixed != null -> year * fixed.sum() + fixed.take(month - 1).sum() + day - 1
        julian -> daysFromJulian(year, month, day)
        else -> daysFromCivil(year, month, day)
    }
    var ms = days * CfTime.DAY + (g[4].toLongOrNull() ?: 0) * 3_600_000L + (g[5].toLongOrNull() ?: 0) * 60_000L + (g[6].toLongOrNull() ?: 0) * 1000L
    if (g[7].isNotEmpty()) ms += (("0." + g[7]).toDouble() * 1000).toLong()
    val zone = g[8]
    if (zone.isNotEmpty() && zone[0] in "+-") {
        val digits = zone.substring(1).replace(":", "")
        val hours = digits.take(if (digits.length > 2) digits.length - 2 else digits.length).toInt()
        val minutes = if (digits.length > 2) digits.takeLast(2).toInt() else 0
        val offset = (hours * 60 + minutes) * 60_000L
        ms -= if (zone[0] == '+') offset else -offset
    }
    return CfTime(millis, ms, fixed)
}

/** The days from 1970-01-01 of a date of the Julian calendar (by its Julian day number). */
private fun daysFromJulian(year: Long, month: Int, day: Int): Long {
    val a = (14 - month) / 12
    val y = year + 4800 - a
    val m = month + 12 * a - 3
    val julianDay = day + (153 * m + 2) / 5 + 365 * y + y.floorDiv(4L) - 32083
    return julianDay - 2_440_588
}

/** The days from 1970-01-01 of a date of the proleptic Gregorian calendar (Howard Hinnant's algorithm). */
private fun daysFromCivil(year: Long, month: Int, day: Int): Long {
    val y = if (month <= 2) year - 1 else year
    val era = (if (y >= 0) y else y - 399) / 400
    val yoe = y - era * 400
    val mp = (month + 9) % 12
    val doy = (153 * mp + 2) / 5 + day - 1
    val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
    return era * 146097 + doe - 719468
}
