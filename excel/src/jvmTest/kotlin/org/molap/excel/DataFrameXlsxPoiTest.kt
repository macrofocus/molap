/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.molap.dataframe.dataFrameOf
import org.molap.exporter.DataFrameXlsx
import java.io.ByteArrayInputStream
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The workbooks of DataFrameXlsx (common code) read back with Apache POI: values, types, formats, the header. */
class DataFrameXlsxPoiTest {
    private val frame = dataFrameOf("name", "price", "share", "count", "ok", "day", "at", "time", "site")(
        "Zürich & <Co>", 1234.5, 0.125, 2, true, LocalDate(2024, 1, 15), LocalDateTime(2024, 1, 15, 6, 30, 15), LocalTime(18, 0), "https://example.com/a?x=1&y=ü",
        "  Genève\u0001", null, -0.5, 3, false, LocalDate(1900, 1, 1), null, null, "not a link",
        "Bern", Double.NaN, 1.0, 4, null, null, Instant.parse("2025-06-30T12:00:00Z"), null, "https://example.com/b",
    )

    private fun write() = DataFrameXlsx.write(
        frame,
        labels = { if (it == "price") "Price (CHF)" else null },
        formats = {
            when (it) {
                "price" -> DataFrameXlsx.formatCode("'CHF' #,##0.00")
                "share" -> DataFrameXlsx.formatCode("0.0%")
                "day" -> "dd.mm.yyyy"
                else -> null
            }
        },
        sheetName = "Prices",
        hyperlinks = { it == "site" },
    )

    @Test
    fun valuesAndTypes() {
        XSSFWorkbook(ByteArrayInputStream(write())).use { workbook ->
            assertEquals(1, workbook.numberOfSheets)
            val sheet = workbook.getSheet("Prices")
            assertEquals(3, sheet.lastRowNum)
            val header = sheet.getRow(0)
            assertEquals(
                listOf("name", "Price (CHF)", "share", "count", "ok", "day", "at", "time", "site"),
                (0 until 9).map { header.getCell(it).stringCellValue },
            )
            fun cell(r: Int, c: Int) = sheet.getRow(r).getCell(c)

            assertEquals(CellType.STRING, cell(1, 0).cellType)
            assertEquals("Zürich & <Co>", cell(1, 0).stringCellValue)
            // The control character removed, the spaces kept
            assertEquals("  Genève", cell(2, 0).stringCellValue)
            assertEquals(CellType.NUMERIC, cell(1, 1).cellType)
            assertEquals(1234.5, cell(1, 1).numericCellValue)
            assertNull(cell(2, 1))
            assertNull(cell(3, 1))
            assertEquals(-0.5, cell(2, 2).numericCellValue)
            assertEquals(4.0, cell(3, 3).numericCellValue)
            assertEquals(CellType.BOOLEAN, cell(1, 4).cellType)
            assertEquals(true, cell(1, 4).booleanCellValue)
            assertEquals(false, cell(2, 4).booleanCellValue)
            assertNull(cell(3, 4))
            // Dates
            assertTrue(DateUtil.isCellDateFormatted(cell(1, 5)))
            assertEquals(java.time.LocalDateTime.of(2024, 1, 15, 0, 0), cell(1, 5).localDateTimeCellValue)
            assertEquals(java.time.LocalDateTime.of(1900, 1, 1, 0, 0), cell(2, 5).localDateTimeCellValue)
            assertTrue(DateUtil.isCellDateFormatted(cell(1, 6)))
            assertEquals(java.time.LocalDateTime.of(2024, 1, 15, 6, 30, 15), cell(1, 6).localDateTimeCellValue)
            assertEquals(java.time.LocalDateTime.of(2025, 6, 30, 12, 0), cell(3, 6).localDateTimeCellValue)
            assertTrue(DateUtil.isCellDateFormatted(cell(1, 7)))
            assertEquals(0.75, cell(1, 7).numericCellValue)
            // Hyperlinks
            assertEquals("https://example.com/a?x=1&y=%C3%BC", cell(1, 8).hyperlink?.address)
            assertEquals("https://example.com/a?x=1&y=ü", cell(1, 8).stringCellValue)
            assertNull(cell(2, 8).hyperlink)
            assertEquals("https://example.com/b", cell(3, 8).hyperlink?.address)
            assertTrue(workbook.getFontAt(cell(1, 8).cellStyle.fontIndex).underline.toInt() != 0)
        }
    }

    @Test
    fun formatsAndHeader() {
        XSSFWorkbook(ByteArrayInputStream(write())).use { workbook ->
            val sheet = workbook.getSheetAt(0)
            fun cell(r: Int, c: Int) = sheet.getRow(r).getCell(c)
            assertEquals("\"CHF\" #,##0.00", cell(1, 1).cellStyle.dataFormatString)
            assertEquals("0.0%", cell(1, 2).cellStyle.dataFormatString)
            assertEquals("dd.mm.yyyy", cell(1, 5).cellStyle.dataFormatString)
            assertEquals("yyyy-mm-dd hh:mm:ss", cell(1, 6).cellStyle.dataFormatString)
            assertEquals("hh:mm:ss", cell(1, 7).cellStyle.dataFormatString)
            assertEquals("General", cell(1, 3).cellStyle.dataFormatString)
            val formatter = DataFormatter(Locale.US)
            assertEquals("CHF 1,234.50", formatter.formatCellValue(cell(1, 1)))
            assertEquals("12.5%", formatter.formatCellValue(cell(1, 2)))
            assertEquals("15.01.2024", formatter.formatCellValue(cell(1, 5)))
            assertEquals("2024-01-15 06:30:15", formatter.formatCellValue(cell(1, 6)))
            // The header bold, frozen, with an autofilter
            for (c in 0 until 9) assertTrue(workbook.getFontAt(cell(0, c).cellStyle.fontIndex).bold)
            assertFalse(workbook.getFontAt(cell(1, 0).cellStyle.fontIndex).bold)
            val pane = assertNotNull(sheet.paneInformation)
            assertTrue(pane.isFreezePane)
            assertEquals(1, pane.horizontalSplitPosition.toInt())
            assertEquals(0, pane.verticalSplitPosition.toInt())
            assertEquals("A1:I4", sheet.ctWorksheet.autoFilter.ref)
            // The widths from the contents: the long hyperlinks wider than the counts
            assertTrue(sheet.getColumnWidth(8) > sheet.getColumnWidth(3))
            assertTrue(sheet.getColumnWidth(3) >= 6 * 256)
        }
    }

    /** The values of the JVM (java.util.Date of JDBC, java.time) as dates; Excel's escapes and carriage returns. */
    @Test
    fun platformValuesAndEscapes() {
        val df = dataFrameOf("date", "local", "text")(
            java.util.Date(Instant.parse("2024-01-15T12:00:00Z").toEpochMilliseconds()), java.time.LocalDate.of(2024, 1, 15), "a\r\nb",
            java.sql.Timestamp(0), java.time.LocalDateTime.of(2024, 1, 15, 6, 30), "_x0041_",
        )
        XSSFWorkbook(ByteArrayInputStream(DataFrameXlsx.write(df))).use { workbook ->
            val sheet = workbook.getSheetAt(0)
            fun cell(r: Int, c: Int) = sheet.getRow(r).getCell(c)
            assertTrue(DateUtil.isCellDateFormatted(cell(1, 0)))
            assertEquals(java.time.LocalDateTime.of(2024, 1, 15, 12, 0), cell(1, 0).localDateTimeCellValue)
            assertEquals(java.time.LocalDateTime.of(1970, 1, 1, 0, 0), cell(2, 0).localDateTimeCellValue)
            assertTrue(DateUtil.isCellDateFormatted(cell(1, 1)))
            assertEquals(java.time.LocalDateTime.of(2024, 1, 15, 0, 0), cell(1, 1).localDateTimeCellValue)
            assertEquals("yyyy-mm-dd", cell(1, 1).cellStyle.dataFormatString)
            assertEquals(java.time.LocalDateTime.of(2024, 1, 15, 6, 30), cell(2, 1).localDateTimeCellValue)
            assertEquals("a\r\nb", cell(1, 2).stringCellValue)
            assertEquals("_x0041_", cell(2, 2).stringCellValue)
        }
    }

    /** A larger table, its strings shared, read back whole. */
    @Test
    fun manyRows() {
        val n = 20_000
        val values = ArrayList<Any?>()
        for (i in 0 until n) {
            values += "Category ${i % 7}"
            values += i * 0.5
        }
        val big = dataFrameOf("category", "value")(*values.toTypedArray())
        val bytes = DataFrameXlsx.write(big)
        XSSFWorkbook(ByteArrayInputStream(bytes)).use { workbook ->
            val sheet = workbook.getSheetAt(0)
            assertEquals(n, sheet.lastRowNum)
            assertEquals(9, workbook.sharedStringSource.uniqueCount) // the two labels and the seven categories
            for (i in listOf(0, 1, 999, n - 1)) {
                assertEquals("Category ${i % 7}", sheet.getRow(i + 1).getCell(0).stringCellValue)
                assertEquals(i * 0.5, sheet.getRow(i + 1).getCell(1).numericCellValue)
            }
        }
    }
}
