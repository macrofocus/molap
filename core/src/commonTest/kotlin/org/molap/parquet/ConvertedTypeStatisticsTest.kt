/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteArraySource
import org.molap.io.LittleEndian
import org.molap.io.runNow
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The statistics of the columns of the older writers, marked only with the legacy convertedType DATE, TIMESTAMP_MILLIS
 * or TIMESTAMP_MICROS (no logicalType), are bounds in epoch milliseconds, as for the logical types.
 */
class ConvertedTypeStatisticsTest {
    private fun int(v: Int) = ByteArray(4).also { LittleEndian.putInt(it, 0, v) }
    private fun long(v: Long) = ByteArray(8).also { LittleEndian.putLong(it, 0, v) }

    /** A file of a footer only: one row group whose columns have the statistics [min] to [max]. */
    private fun file(vararg columns: Triple<SchemaElement, ByteArray, ByteArray>): ParquetFile {
        val chunks = columns.map { (e, min, max) ->
            ColumnChunk(fileOffset = 4, metaData = ColumnMetaData(e.type!!, listOf(0), listOf(e.name), Codec.UNCOMPRESSED, 1, 0, 0, 4,
                statistics = Statistics(minValue = min, maxValue = max)))
        }
        val metadata = FileMetaData(1, listOf(SchemaElement("schema", numChildren = columns.size)) + columns.map { it.first }, 1,
            listOf(RowGroup(chunks, 0, 1)))
        val footer = ParquetThrift.writeFileMetaData(metadata)
        val bytes = ParquetFile.MAGIC + footer + int(footer.size) + ParquetFile.MAGIC
        return runNow { ParquetFile.open(ByteArraySource(bytes)) }
    }

    @Test
    fun legacyDatesAndTimestampsInMilliseconds() {
        val day = 20_454 // 2026-01-01
        val ms = day * 86_400_000L
        val parquet = file(
            Triple(SchemaElement("d", PhysicalType.INT32, repetition = Repetition.REQUIRED, convertedType = ConvertedType.DATE), int(day), int(day + 1)),
            Triple(SchemaElement("tms", PhysicalType.INT64, repetition = Repetition.REQUIRED, convertedType = ConvertedType.TIMESTAMP_MILLIS), long(ms), long(ms + 1_000)),
            Triple(SchemaElement("tus", PhysicalType.INT64, repetition = Repetition.REQUIRED, convertedType = ConvertedType.TIMESTAMP_MICROS), long(ms * 1_000), long((ms + 1_000) * 1_000)),
            Triple(SchemaElement("n", PhysicalType.INT32, repetition = Repetition.REQUIRED), int(day), int(day + 1)),
        )
        assertEquals(ms.toDouble() to (ms + 86_400_000L).toDouble(), parquet.bounds(parquet.column("d")!!, 0))
        assertEquals(ms.toDouble() to (ms + 1_000).toDouble(), parquet.bounds(parquet.column("tms")!!, 0))
        assertEquals(ms.toDouble() to (ms + 1_000).toDouble(), parquet.bounds(parquet.column("tus")!!, 0))
        // a plain int is not scaled
        assertEquals(day.toDouble() to (day + 1).toDouble(), parquet.bounds(parquet.column("n")!!, 0))
        // the row group is kept for a time window that it overlaps, and skipped otherwise
        for (c in listOf("d", "tms", "tus")) {
            assertEquals(listOf(0), parquet.rowGroupsOverlapping(c, (ms + 500).toDouble(), null), c)
            assertEquals(emptyList(), parquet.rowGroupsOverlapping(c, null, (ms - 1).toDouble()), c)
        }
    }
}
