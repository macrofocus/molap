/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.molap.dataframe.DataFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * An OpenDocument spreadsheet written by LibreOffice (companies.ods, from a CSV file): the column names of its first
 * row, numbers, text and dates, the empty row skipped.
 */
class ReadOdsTest {
    @OptIn(ExperimentalTime::class)
    @Test
    fun readsTheFirstSheet() {
        val dataFrame = javaClass.getResourceAsStream("/companies.ods")!!.use { DataFrame.readOds(it) }
        assertEquals(listOf("Company", "Sector", "Value", "Share", "Founded"), dataFrame.columns().toList())
        assertEquals(3, dataFrame.rowCount)
        assertEquals("Cobalt Systems", dataFrame.getValueAt(2, "Company"))
        assertEquals(20.5, (dataFrame.getValueAt(1, "Value") as Number).toDouble())
        assertEquals(0.125, (dataFrame.getValueAt(1, "Share") as Number).toDouble())
        assertEquals(null, dataFrame.getValueAt(2, "Share"))
        assertEquals(Instant.parse("1998-09-04T00:00:00Z"), dataFrame.getValueAt(0, "Founded"))
    }
}
