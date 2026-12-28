/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.util.LocaleUtil
import java.util.Locale
import java.util.TimeZone
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The numbers shown as text by the common reader ([ExcelNumberFormat]) as by POI's DataFormatter for CSV. */
class ExcelNumberFormatTest {
    @BeforeTest
    fun utc() = LocaleUtil.setUserTimeZone(TimeZone.getTimeZone("UTC"))

    @AfterTest
    fun reset() = LocaleUtil.resetUserTimeZone()

    private val formatter = DataFormatter(Locale.ENGLISH, true)

    private val values = listOf(
        0.0, 1.0, -1.0, 0.5, 0.2, 0.125, 1.005, 2.5, 12.345, 1234.5678, -1234.5678, 1234567.891, 0.000123456, 1e-10, 1.5e-12,
        12345678901.5, 123456789012.0, 1e15, 3.14159265358979, 99.995, 0.0005, 45000.0, 45000.75, 43831.5, 60.0, 61.0, 1.0 / 3,
    )

    // Not 23 to 36, the dates of East Asian versions of Excel, which POI formats as "reserved-0x17", nor 48, "##0.0E+0",
    // whose digits POI's DecimalFormat shows differently from Excel
    private val formats = (0..49).filter { it !in 23..36 && it != 48 }.map { it to null } + listOf(
        164 to "0.000", 164 to "#,##0.0", 164 to "0.0%", 164 to "$#,##0.00", 164 to "#,##0,", 164 to "#,##0.00,,\"M\"",
        164 to "0.0E+00", 164 to "\"Total: \"0.00", 164 to "# ?/8", 164 to "?/?", 164 to "#,##0,\"K\"", 164 to "[Red]0.00;[Blue]-0.00", 164 to "0.00;(0.00);\"zero\"",
        164 to "[$€-407] #,##0.00", 164 to "#,##0 \"kg\"", 164 to "yyyy-mm-dd", 164 to "dd/mm/yyyy", 164 to "d mmmm yyyy",
        164 to "dddd, mmmm d, yyyy", 164 to "yyyy-mm-dd hh:mm:ss", 164 to "hh:mm", 164 to "h:mm:ss AM/PM", 164 to "mmm yy",
        164 to "[$-409]mmmm d, yyyy;@", 164 to "m/d/yyyy h:mm", 164 to "[h]:mm", 164 to "mm:ss.00", 164 to "yyyy", 164 to "#.##",
        164 to "#", 164 to "0", 164 to "General", 164 to "@", 164 to "0.00_);(0.00)", 164 to "_-* #,##0.00_-;-* #,##0.00_-;_-* \"-\"??_-;_-@_-",
    )

    /** Through the cells of a workbook, as the POI reader formats them (formatCellValue). */
    @Test
    fun formatsAsPoi() {
        val differences = ArrayList<String>()
        var count = 0
        HSSFWorkbook().use { workbook ->
            val row = workbook.createSheet().createRow(0)
            val dataFormat = workbook.createDataFormat()
            for ((index, code) in formats) {
                val style = workbook.createCellStyle()
                style.dataFormat = code?.let { dataFormat.getFormat(it) } ?: index.toShort()
                val format = ExcelNumberFormat.of(style.dataFormat.toInt(), style.dataFormatString)
                for (value in values) {
                    // POI shows an hour less for the elapsed times of millions of days
                    if (value > 1E6 && format.isDate) continue
                    count++
                    val cell = row.createCell(0)
                    cell.setCellValue(value)
                    cell.cellStyle = style
                    val poi = formatter.formatCellValue(cell)
                    val common = format.format(value, false)
                    if (poi != common) differences.add("${format.code} $value: \"$poi\" / \"$common\"")
                }
            }
        }
        println("${count - differences.size} of $count as POI")
        assertTrue(differences.isEmpty(), differences.joinToString("\n"))
    }

    @Test
    fun datesAsPoi() {
        for ((index, code) in formats) {
            val format = ExcelNumberFormat.of(index, code)
            assertEquals(DateUtil.isADateFormat(index, format.code), format.isDate, format.code)
        }
        for (value in values.filter { ExcelNumberFormat.isValidDate(it) } + listOf(0.999999, 59.0, 60.0, 61.0, 2958465.5)) {
            for (date1904 in listOf(false, true)) {
                assertEquals(DateUtil.getJavaDate(value, date1904).time, ExcelNumberFormat.excelDateMillis(value, date1904), "$value $date1904")
            }
        }
    }
}
