/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import kotlinx.datetime.LocalDate
import org.molap.dataframe.dataFrameOf
import org.molap.exporter.DataFrameXlsx
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** The workbooks of DataFrameXlsx read back in common code, on every platform (on the JVM, DataFrameXlsxPoiTest with POI). */
@OptIn(ExperimentalTime::class)
class DataFrameXlsxCommonTest {
    @Test
    fun readBack() {
        val frame = dataFrameOf("name", "price", "count", "ok", "day", "site")(
            "Zürich & <Co>", 1234.5, 2, true, LocalDate(2024, 1, 15), "https://example.com/a",
            "Genève", null, 3, false, LocalDate(2025, 6, 30), "not a link",
            "Bern", -0.25, 4, true, null, "https://example.com/b",
        )
        val bytes = DataFrameXlsx.write(
            frame,
            labels = { if (it == "price") "Price (CHF)" else null },
            formats = { if (it == "price") DataFrameXlsx.formatCode("#,##0.00") else null },
            hyperlinks = { it == "site" },
        )
        val workbook = ExcelWorkbook.read(bytes)
        assertEquals(listOf("Data"), workbook.sheets.map { it.name })
        val back = readExcelWorkbook(bytes, null, null, null)
        assertEquals(listOf("name", "Price (CHF)", "count", "ok", "day", "site"), back.columns().toList())
        fun column(name: String) = (0 until back.rowCount).map { back.getValueAt(it, name) }
        assertEquals(listOf("Zürich & <Co>", "Genève", "Bern"), column("name"))
        assertEquals(listOf(1234.5, null, -0.25), column("Price (CHF)"))
        assertEquals(listOf(2, 3, 4), column("count").map { (it as Number).toInt() })
        assertEquals(listOf(true, false, true), column("ok"))
        assertEquals(listOf(Instant.parse("2024-01-15T00:00:00Z"), Instant.parse("2025-06-30T00:00:00Z"), null), column("day"))
        assertEquals(listOf("https://example.com/a", "not a link", "https://example.com/b"), column("site"))
        // The formats of the cells
        val sheet = workbook.sheet("Data")!!
        assertEquals(4, workbook.rows(sheet).size)
        val cells = sheet.rows().drop(1).first()
        assertEquals("#,##0.00", cells.cell(1)!!.format.code)
        assertEquals("yyyy-mm-dd", cells.cell(4)!!.format.code)
        assertEquals("1,234.50", workbook.text(cells.cell(1)!!))
    }

    /** The texts Excel decodes (_xHHHH_) and the carriage returns read back as they were. */
    @Test
    fun escapedTexts() {
        val texts = listOf("a\r\nb", "_x0041_", "x_x005F_y", "_x12_")
        val frame = dataFrameOf("text")(*texts.toTypedArray())
        val back = readExcelWorkbook(DataFrameXlsx.write(frame), null, null, null)
        assertEquals(texts, (0 until back.rowCount).map { back.getValueAt(it, "text") })
    }
}
