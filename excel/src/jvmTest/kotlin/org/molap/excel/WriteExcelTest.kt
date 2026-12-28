/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.molap.csv.readCsv
import org.molap.dataframe.DataFrame
import org.molap.dataframe.dataFrameOf
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class WriteExcelTest {
    @Test
    fun writesWhatReadExcelReads() {
        val df = dataFrameOf("name", "price", "count", "ok")("a", 1.5, 2, true, "b", null, 3, false, "c", 2.25, 4, null)
        val bytes = ByteArrayOutputStream().also { df.writeExcel(it) }.toByteArray()
        val back = DataFrame.readExcel(ByteArrayInputStream(bytes))
        assertEquals(listOf("name", "price", "count", "ok"), back.columns().toList())
        assertEquals(listOf("a", "b", "c"), back.rows().map { back.getValueAt(it, "name") })
        assertEquals(listOf(1.5, null, 2.25), back.rows().map { back.getValueAt(it, "price") })
        assertEquals(listOf(2, 3, 4), back.rows().map { (back.getValueAt(it, "count") as Number).toInt() })
        assertEquals(listOf(true, false, null), back.rows().map { back.getValueAt(it, "ok") })
    }

    /** A frame exported to Excel, read back. */
    @Test
    fun roundTrip() {
        val dataFrame = DataFrame.readCsv("name,count,share,date\nalpha,1,0.5,2024-01-15\nbeta,22,,2025-06-30\n\"gamma, the third\",333,1.25,\n")
        val file = File.createTempFile("export", ".xlsx").apply { deleteOnExit() }
        dataFrame.writeExcel(file)
        val read = DataFrame.readExcel(file)
        assertEquals(dataFrame.columns().toList(), read.columns().toList())
        assertEquals(3, read.rowCount)
        for (row in 0 until 3) {
            for (column in listOf("name", "count", "share")) {
                assertEquals(dataFrame.getValueAt(row, column), read.getValueAt(row, column), "$column of row $row")
            }
            assertEquals(dataFrame.getValueAt(row, "date")?.toString(), read.getValueAt(row, "date")?.toString(), "date of row $row")
        }
    }
}
