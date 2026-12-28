/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.datetime

import kotlinx.datetime.*
import kotlinx.datetime.format.DateTimeComponents
import kotlinx.datetime.format.alternativeParsing
import kotlinx.datetime.format.char
import kotlinx.datetime.format.optional
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import org.molap.platform.sharedLazy

/**
 * An instant and the time zone it is shown in; compared by the instant.
 *
 * @author Luc Girardin
 */
data class DateTimeTz(val datetime: Instant, val offset: TimeZone) : Comparable<DateTimeTz> {
    /** The date and time in ISO 8601 without separators, with the offset of the zone. */
    fun toISOBasicString() : String {
        return datetime.format(isoBasicFormat, offset = offset.offsetAt(datetime)) // .replace(":", "")
    }

    /** The date and time in ISO 8601, with the offset of the zone. */
    fun toISOString() : String {
        return datetime.format(isoFormat, offset = offset.offsetAt(datetime))
    }

    /** The instant in ISO 8601, in UTC. */
    fun toUTCString() : String {
        return datetime.toString()
    }

    override fun compareTo(other: DateTimeTz): Int {
        return this.datetime.compareTo(other.datetime)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false

        other as DateTimeTz

        return datetime == other.datetime
    }

    override fun hashCode(): Int {
        return datetime.hashCode()
    }

    companion object {
        internal val ISO_TIME_BASIC by sharedLazy {
            DateTimeComponents.Format {
                char('T')
                hour()
                minute()
                alternativeParsing({
                    // intentionally empty
                }) {
                    second()
                    optional {
                        char('.')
                        secondFraction(1, 9)
                    }
                }
            }
        }

        /** The format of [toISOBasicString]. */
        val isoBasicFormat by sharedLazy {
            // ToDo: Fail to parse 20250320T185500Z
            DateTimeComponents.Format {
                date(LocalDate.Formats.ISO_BASIC)
                // ToDo: LocalTime.Formats.ISO_BASIC should be added to kotlinx-datetime
//                char('T')
//                time(LocalTime.Formats.ISO)
                dateTimeComponents(ISO_TIME_BASIC)
                offset(UtcOffset.Formats.ISO_BASIC)
            }
        }

        /** The format of [toISOString]. */
        val isoFormat by sharedLazy {
            DateTimeComponents.Format {
                date(LocalDate.Formats.ISO)
                char('T')
                time(LocalTime.Formats.ISO)
                offset(UtcOffset.Formats.ISO)
            }
        }
    }
}