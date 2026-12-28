/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(kotlin.time.ExperimentalTime::class)

package org.molap.parquet

import org.molap.io.FileSource
import org.molap.io.RandomAccessSource
import org.molap.io.runNow
import org.molap.dataframe.AppendableDataFrame
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Only the row groups that may hold the rows wanted are read. */
class RowGroupSkippingTest {
    /** A source counting the bytes read. */
    private class Counting(private val source: RandomAccessSource) : RandomAccessSource {
        var bytes = 0L
        override val size: Long get() = source.size
        override val isSynchronous: Boolean get() = source.isSynchronous
        override suspend fun read(offset: Long, length: Int): ByteArray = source.read(offset, length).also { bytes += it.size }
        override fun close() = source.close()
    }

    @Test
    fun aTimeWindowAndSomeIds() {
        val file = Files.createTempFile("history", ".parquet").toFile()
        try {
            // 200 meters over 1,000 hours, in time order (as live data arrives): 200,000 rows in small row groups
            val start = Instant.parse("2026-01-01T00:00:00Z").toEpochMilliseconds()
            val data = AppendableDataFrame(listOf("Meter" to String::class, "Time" to Instant::class, "Load" to Double::class))
            for (h in 0 until 1_000) data.append((0 until 200).map { m ->
                listOf<Any?>("meter %03d".format(m), Instant.fromEpochMilliseconds(start + h * 3_600_000L), h + m / 1000.0)
            })
            data.writeParquet(file, rowGroupSize = 256L shl 10)
            val whole = Counting(FileSource(file))
            val parquet = runNow { ParquetFile.open(whole) }
            val groups = parquet.metadata.rowGroups.size
            assertTrue(groups > 20, "$groups row groups")
            val time = parquet.column("Time")!!
            val (low, high) = parquet.bounds(time, 0)!!
            assertEquals(start.toDouble(), low)
            assertTrue((high as Double) > start)

            // The last 100 hours: a tenth of the row groups, and of the bytes
            val from = (start + 900 * 3_600_000L).toDouble()
            val selected = parquet.rowGroupsOverlapping("Time", from, null)
            assertTrue(selected.size in 1..groups / 5, "${selected.size} of $groups")
            val counting = Counting(FileSource(file))
            val window = ParquetDataFrame.of(runNow { ParquetFile.open(counting) }, rowGroups = selected)
            val footer = counting.bytes
            val loads = (0 until window.rowCount).map { window.getValueAt(it, "Load") as Double }
            val timeBytes = counting.bytes - footer
            // All the rows of the window, few more (those of the first row group selected before it)
            val inWindow = (0 until window.rowCount).count { (window.getValueAt(it, "Time") as Instant).toEpochMilliseconds() >= from }
            assertEquals(100 * 200, inWindow)
            assertTrue(window.rowCount < 100 * 200 + 200_000 / groups * 2, "${window.rowCount}")
            assertEquals(999.199, loads.last(), 1e-9)
            assertTrue(timeBytes < file.length() / 4, "$timeBytes of ${file.length()} bytes read")

            // Some meters: in time order, every row group holds every meter: none skipped (the ids need a file sorted by id)
            assertEquals(groups, parquet.rowGroupsContaining("Meter", listOf("meter 007")).size)
            // Out of range: none
            assertTrue(parquet.rowGroupsOverlapping("Time", (start - 1).toDouble() - 1e9, (start - 1).toDouble()).isEmpty())
        } finally {
            file.delete()
        }
    }

    @Test
    fun sortedByIdTheIdsSkipToo() {
        val file = Files.createTempFile("by-id", ".parquet").toFile()
        try {
            val data = AppendableDataFrame(listOf("Meter" to String::class, "Hour" to Int::class, "Load" to Double::class))
            for (m in 0 until 200) data.append((0 until 1_000).map { h -> listOf<Any?>("meter %03d".format(m), h, h * 1.0) })
            data.writeParquet(file, rowGroupSize = 256L shl 10)
            val parquet = runNow { ParquetFile.open(FileSource(file)) }
            val groups = parquet.rowGroupsContaining("Meter", listOf("meter 007", "meter 150"))
            assertTrue(groups.size <= 4, "${groups.size} of ${parquet.metadata.rowGroups.size}")
            val frame = ParquetDataFrame.of(parquet, rowGroups = groups)
            val meters = (0 until frame.rowCount).map { frame.getValueAt(it, "Meter") }.toSet()
            assertTrue("meter 007" in meters && "meter 150" in meters)
            assertEquals(1_000, (0 until frame.rowCount).count { frame.getValueAt(it, "Meter") == "meter 007" })
        } finally {
            file.delete()
        }
    }
}
