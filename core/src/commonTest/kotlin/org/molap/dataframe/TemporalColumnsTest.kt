/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.dataframe

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import org.molap.convert.ToInstantTypeConverter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** The dates and times without a time zone (Parquet DATE and TIMESTAMP) as instants, in UTC. */
class TemporalColumnsTest {
    private fun frame(): DataFrame<Int, String, Any?> =
        ColumnStoreBuilder("Name" to String::class, "Day" to LocalDate::class, "Time" to LocalDateTime::class, "Value" to Double::class)
            .addRow("a", LocalDate(2024, 1, 15), LocalDateTime(2024, 7, 1, 13, 30), 1.5)
            .addRow("b", null, LocalDateTime(1969, 12, 31, 23, 59, 59), 2.5)
            .addRow("c", LocalDate(2024, 7, 1), null, null)
            .build()

    @Test
    fun columnsOfLocalDatesAndTimesBecomeInstantsInUtc() {
        val converted = TemporalColumns.toInstants(frame())
        // The same columns in the same place, the dates and times as instants
        assertEquals(listOf("Name", "Day", "Time", "Value"), converted.columns().toList())
        assertEquals(listOf(String::class, Instant::class, Instant::class, Double::class), converted.columns().map { converted.getColumnClass(it) }.toList())
        // Midnight in UTC, whatever the time zone of the machine (summer or winter)
        assertEquals(Instant.parse("2024-01-15T00:00:00Z"), converted.getValueAt(0, "Day"))
        assertEquals(Instant.parse("2024-07-01T00:00:00Z"), converted.getValueAt(2, "Day"))
        assertEquals(Instant.parse("2024-07-01T13:30:00Z"), converted.getValueAt(0, "Time"))
        assertEquals(Instant.parse("1969-12-31T23:59:59Z"), converted.getValueAt(1, "Time"))
        assertNull(converted.getValueAt(1, "Day"))
        assertNull(converted.getValueAt(2, "Time"))
        assertEquals("b", converted.getValueAt(1, "Name"))
        assertEquals(2.5, converted.getValueAt(1, "Value"))
        // Read at once (writers, statistics) as cell by cell
        val slice = converted.columnSlice("Day")!!
        assertEquals(listOf(Instant.parse("2024-01-15T00:00:00Z"), null, Instant.parse("2024-07-01T00:00:00Z")), List(slice.size) { slice[it] })
    }

    @Test
    fun aFrameWithoutLocalDatesIsKept() {
        val frame = ColumnStoreBuilder("When" to Instant::class, "Value" to Double::class).addRow(Instant.fromEpochMilliseconds(0), 1.0).build()
        assertSame<DataFrame<Int, String, Any?>>(frame, TemporalColumns.toInstants(frame))
    }

    /** One policy: that of the CSV dates converted by molap (ToInstantTypeConverter) and of the Parquet timestamps. */
    @Test
    fun valuesAsTheConverterOfMolap() {
        assertTrue(TemporalColumns.isLocalTemporalType(LocalDate::class))
        assertTrue(TemporalColumns.isLocalTemporalType(LocalDateTime::class))
        assertEquals(false, TemporalColumns.isLocalTemporalType(Instant::class))
        assertEquals(1_705_276_800_000.0, TemporalColumns.epochMillis(LocalDate(2024, 1, 15)))
        assertEquals(1_719_840_600_000.0, TemporalColumns.epochMillis(LocalDateTime(2024, 7, 1, 13, 30)))
        assertTrue(TemporalColumns.epochMillis("2024-01-15").isNaN())

        val values = arrayOf<Any?>(LocalDate(2024, 1, 15), LocalDateTime(2024, 7, 1, 13, 30))
        val converted = arrayOfNulls<Any?>(values.size)
        ToInstantTypeConverter().convert(object : org.molap.convert.TypeConverter.Input {
            override fun getType() = Any::class
            override fun get(index: Int) = values[index]
            override fun size() = values.size
        }, object : org.molap.convert.TypeConverter.Output {
            override fun setType(type: kotlin.reflect.KClass<*>?) {}
            override fun set(index: Int, value: Any?) { converted[index] = value }
        })
        assertEquals(values.map { TemporalColumns.toInstant(it) }, converted.toList())
    }
}
