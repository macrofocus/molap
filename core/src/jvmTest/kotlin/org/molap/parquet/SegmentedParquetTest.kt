/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.dataframe.SegmentedDataFrame
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The history of live data in Parquet files and its tail in memory, as one table. */
class SegmentedParquetTest {
    private fun hour(t: Int) = (0 until 3).map { listOf<Any?>("meter $it", t, t * 10.0 + it) }

    @Test
    fun historyAndTail() {
        val folder = Files.createTempDirectory("segments").toFile()
        try {
            val data = SegmentedDataFrame(listOf("Meter" to String::class, "Hour" to Int::class, "Load" to Double::class))
            val events = ArrayList<DataFrameEvent<Int, String>>()
            data.addDataFrameListener(object : DataFrameListener<Int, String> {
                override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                    events += event
                }
            })
            for (t in 0 until 4) data.append(hour(t))
            assertEquals(12, data.rowCount)
            // The tail written to a Parquet file, read back: the same rows, nothing announced
            val first = data.flushToParquet(folder)!!
            assertTrue(first.length() > 0)
            assertEquals(4, events.size)
            assertEquals(12, data.historyRowCount)
            assertEquals(0, data.tail.rowCount)
            assertEquals(12, data.rowCount)
            // New rows after the history: numbered after it
            data.append(hour(4))
            assertEquals(DataFrameEvent.Kind.Appended, events.last().kind)
            assertEquals(listOf(12, 13, 14), events.last().affectedRows!!.toList())
            data.flushToParquet(folder)
            data.append(hour(5))
            // Read across the segments and the tail
            assertEquals(18, data.rowCount)
            assertEquals("meter 2", data.getValueAt(2, "Meter"))
            assertEquals(31.0, (data.getValueAt(10, "Load") as Number).toDouble())
            assertEquals(4, (data.getValueAt(12, "Hour") as Number).toInt())
            assertEquals(52.0, (data.getValueAt(17, "Load") as Number).toDouble())
            // The oldest segment dropped (a window kept): its rows removed, announced
            val dropped = data.dropOldest(1)
            assertEquals(1, dropped.size)
            assertEquals(DataFrameEvent.Kind.Removed, events.last().kind)
            assertEquals((0 until 12).toList(), events.last().affectedRows!!.toList())
            assertEquals(6, data.rowCount)
            assertEquals(4, (data.getValueAt(0, "Hour") as Number).toInt())
        } finally {
            folder.deleteRecursively()
        }
    }
}
