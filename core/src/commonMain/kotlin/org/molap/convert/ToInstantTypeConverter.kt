/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.convert

import kotlinx.datetime.*
import kotlin.reflect.KClass
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Converts dates, with or without a time, to instants, taking them in UTC (a date at its start).
 *
 * @author Luc Girardin
 */
class ToInstantTypeConverter : TypeConverter {
    override fun isConvertable(input: TypeConverter.Input): Boolean {
        return input.getType() == LocalDateTime::class || input.getType() == LocalDate::class
//                || input.getType() == kotlin.time.Instant::class
    }

    override fun convert(input: TypeConverter.Input, output: TypeConverter.Output): KClass<*> {
        for (row in 0..<input.size()) {
            val v: Any? = input.get(row)
            if (v != null) {
                if (v is LocalDateTime) {
                    output.set(row, v.toInstant(TimeZone.UTC))
                } else if(v is LocalDate) {
                    output.set(row, v.atStartOfDayIn(TimeZone.UTC))
//                } else if(v is kotlin.time.Instant) {
//                    output.set(row, Instant.fromEpochMilliseconds(v.toEpochMilliseconds(TimeZone.UTC)))
                } else if (v is Instant) {
                    output.set(row, v)
                } else {
                    output.set(row, null)
                }
            }
        }
        return Instant::class
    }

    override val type: KClass<*>
        get() = Instant::class
}
