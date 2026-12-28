/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteArraySink
import org.molap.io.ByteArraySource
import org.molap.io.runNow
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * The files molap wrote before it wrote its instants and date-times to the microsecond: TIMESTAMP MILLIS columns whose
 * type in the footer is named "Instant" or "LocalDateTime" (now microseconds) are still read in milliseconds, as the
 * column says, not as the name of the type now means.
 */
class MillisecondTimestampsTest {
    @Test
    fun theUnitOfTheColumnWinsOverTheNameOfTheType() {
        val millis = 1_735_689_600_123L // 2025-01-01T00:00:00.123Z
        val sink = ByteArraySink()
        val writer = ParquetWriter(sink, listOf(
            ColumnSpec("t", PhysicalType.INT64, LogicalType.TimestampType(true, TimeUnit.MILLIS), ConvertedType.TIMESTAMP_MILLIS),
            ColumnSpec("dt", PhysicalType.INT64, LogicalType.TimestampType(false, TimeUnit.MILLIS)),
        ))
        writer.writeRowGroup(1) { ColumnValues(ValueKind.LONG, 1, null, longs = longArrayOf(millis)) }
        writer.finish(mapOf(ParquetKeys.COLUMNS to """{"types":{"t":"Instant","dt":"LocalDateTime"}}"""))
        val frame = runNow { ParquetDataFrame.open(ByteArraySource(sink.toByteArray())) }
        assertEquals(Instant.fromEpochMilliseconds(millis), frame.getValueAt(0, "t"))
        assertEquals(LocalDateTime(2025, 1, 1, 0, 0, 0, 123_000_000), frame.getValueAt(0, "dt"))
    }
}
