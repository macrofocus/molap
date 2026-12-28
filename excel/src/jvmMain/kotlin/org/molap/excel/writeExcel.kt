/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.apache.poi.ss.SpreadsheetVersion
import org.apache.poi.ss.usermodel.CellStyle
import org.apache.poi.xssf.streaming.SXSSFWorkbook
import org.molap.dataframe.DataFrame
import org.molap.dataframe.readValues
import java.io.File
import java.io.OutputStream
import kotlin.time.Instant

/**
 * Writes the data frame as a workbook (.xlsx) of one worksheet [sheetName] to [output], after Kotlin DataFrame's
 * writeExcel: the names of the columns in the first row (bold), then a row per row; numbers as numbers (NaN and the
 * infinities left empty), booleans, dates (kotlinx-datetime's LocalDate and LocalDateTime, Instants) as dates, anything
 * else as its text, null empty. Streamed (a window of rows in memory), for data frames of any size. A worksheet holds
 * 1,048,575 rows of data at most: an [IllegalArgumentException] for more.
 */
fun DataFrame<*, *, *>.writeExcel(output: OutputStream, sheetName: String = "Sheet1") {
    val maxRows = SpreadsheetVersion.EXCEL2007.maxRows - 1
    require(rowCount <= maxRows) { "An Excel worksheet holds $maxRows rows at most, not $rowCount" }
    SXSSFWorkbook(256).use { workbook ->
        val sheet = workbook.createSheet(sheetName)
        @Suppress("UNCHECKED_CAST")
        val frame = this as DataFrame<*, Any?, *>
        val columns = frame.columns().toList()
        val bold = workbook.createCellStyle().apply { setFont(workbook.createFont().apply { bold = true }) }
        val dates = workbook.createCellStyle().apply { dataFormat = workbook.creationHelper.createDataFormat().getFormat("yyyy-mm-dd") }
        val times = workbook.createCellStyle().apply { dataFormat = workbook.creationHelper.createDataFormat().getFormat("yyyy-mm-dd hh:mm:ss") }
        val header = sheet.createRow(0)
        columns.forEachIndexed { c, column ->
            header.createCell(c).apply { setCellValue(frame.getColumnName(column) ?: column.toString()); cellStyle = bold }
        }
        val values = columns.map { frame.readValues(it) }
        for (r in 0 until frame.rowCount) {
            val row = sheet.createRow(r + 1)
            for (c in columns.indices) {
                val value = values[c][r] ?: continue
                val cell = row.createCell(c)
                var style: CellStyle? = null
                when (value) {
                    is Double -> if (value.isNaN() || value.isInfinite()) continue else cell.setCellValue(value)
                    is Number -> cell.setCellValue(value.toDouble())
                    is Boolean -> cell.setCellValue(value)
                    is kotlinx.datetime.LocalDate -> { cell.setCellValue(java.time.LocalDate.of(value.year, value.month.ordinal + 1, value.day)); style = dates }
                    is kotlinx.datetime.LocalDateTime -> {
                        cell.setCellValue(java.time.LocalDateTime.of(value.year, value.month.ordinal + 1, value.day, value.hour, value.minute, value.second, value.nanosecond))
                        style = times
                    }
                    is Instant -> { cell.setCellValue(java.util.Date(value.toEpochMilliseconds())); style = times }
                    is java.util.Date -> { cell.setCellValue(value); style = times }
                    else -> cell.setCellValue(value.toString())
                }
                if (style != null) cell.cellStyle = style
            }
        }
        workbook.write(output)
    }
}

/** Writes the data frame as a workbook (.xlsx) [file] (see [writeExcel]). */
fun DataFrame<*, *, *>.writeExcel(file: File, sheetName: String = "Sheet1") = file.outputStream().buffered().use { writeExcel(it, sheetName) }
