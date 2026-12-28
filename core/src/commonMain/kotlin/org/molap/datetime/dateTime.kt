/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.datetime

import kotlinx.datetime.*
import kotlin.time.Duration
import kotlin.time.ExperimentalTime

/** This date with another year, month or day where one is given. */
fun LocalDate.copy(
    year: Int? = null,
    monthNumber: Int? = null,
    dayOfMonth: Int? = null,
) = LocalDate(
    year ?: this.year,
    monthNumber ?: this.month.number,
    dayOfMonth ?: this.day,
)

/** This date and time with other parts where they are given. */
fun LocalDateTime.copy(
    year: Int? = null,
    monthNumber: Int? = null,
    dayOfMonth: Int? = null,
    hour: Int? = null,
    minute: Int? = null,
    second: Int? = null,
    nanosecond: Int? = null,
) = LocalDateTime(
    year ?: this.year,
    monthNumber ?: this.month.number,
    dayOfMonth ?: this.day,
    hour ?: this.hour,
    minute ?: this.minute,
    second ?: this.second,
    nanosecond ?: this.nanosecond,
)

/** The start of the hour. */
fun LocalDateTime.beginningOfHour() : LocalDateTime {
    return this.copy(minute = 0, second = 0, nanosecond = 0)
}

/** The start of the first day of the month. */
fun LocalDateTime.beginningOfMonth() : LocalDateTime {
    return this.date.copy(dayOfMonth = 1).atTime(0, 0)
}

/** This time less the [duration], as on a clock without daylight saving time. */
operator fun LocalDateTime.minus(duration: Duration): LocalDateTime {
    return this.toInstant(TimeZone.UTC).minus(duration).toLocalDateTime(TimeZone.UTC)
}

/** This time less the [period], at the same time of day. */
operator fun LocalDateTime.minus(period: DatePeriod): LocalDateTime {
    return this.date.minus(period).atTime(this.hour, this.minute, this.second, this.nanosecond)
}

/** This time plus the [duration], as on a clock without daylight saving time. */
operator fun LocalDateTime.plus(duration: Duration): LocalDateTime {
    return this.toInstant(TimeZone.UTC).plus(duration).toLocalDateTime(TimeZone.UTC)
}

/** This time plus the [period], at the same time of day. */
operator fun LocalDateTime.plus(period: DatePeriod): LocalDateTime {
    return this.date.plus(period).atTime(this.hour, this.minute, this.second, this.nanosecond)
}

/** The start of the 5 minutes that this time is in, counted from the full hour. */
fun LocalDateTime.startOf5MinutesInterval(): LocalDateTime {
    val truncatedMinutes = (minute / 5) * 5 // Calculate the start of the 5-minute interval
    return copy(
        minute = truncatedMinutes,
        second = 0,
        nanosecond = 0
    )
}

/** The end of the 5 minutes that this time is in, which is the start of the next ones. */
fun LocalDateTime.endOf5MinutesInterval(): LocalDateTime {
    val truncatedMinutes = ((minute / 5) + 1) * 5 // Move to the next 5-minute interval
    val adjustedHour = if (truncatedMinutes >= 60) hour + 1 else hour
    val adjustedMinutes = truncatedMinutes % 60

    // Handle day rollover
    val newDateTime = date.atTime((adjustedHour % 24), adjustedMinutes, 0, 0)

    return if (adjustedHour >= 24) newDateTime.plus(DatePeriod(days = 1)) else newDateTime
}