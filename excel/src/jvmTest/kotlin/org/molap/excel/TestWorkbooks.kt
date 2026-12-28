/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.ss.usermodel.CellStyle
import org.apache.poi.ss.usermodel.FormulaError
import org.apache.poi.ss.usermodel.Row
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.Assume.assumeTrue
import java.io.File
import java.time.LocalDateTime

/** The workbooks of the tests: some made here with Apache POI, and those of the folders given, if any. */
internal object TestWorkbooks {
    /**
     * The workbooks (.xls and .xlsx) of the folders of the system property `molap.test.workbooks` (separated as those of a
     * path): any collection of real ones. The test is skipped without the property.
     */
    fun given(): List<File> {
        val folders = System.getProperty("molap.test.workbooks")
        assumeTrue("No molap.test.workbooks", folders != null)
        return folders.split(File.pathSeparator)
            .onEach { check(File(it).isDirectory) { "Not a folder: $it" } }
            .flatMap { File(it).walkTopDown().filter { file -> file.isFile && file.extension.lowercase() in setOf("xls", "xlsx") } }
            .sortedBy { it.path }
    }

    /** The same workbook in both formats, in temporary files. */
    fun made(): List<File> = listOf("xls" to HSSFWorkbook(), "xlsx" to XSSFWorkbook()).map { (extension, workbook) -> write(workbook, extension) { fill(it) } }

    /** What [content] makes of [workbook], in a temporary file. */
    fun write(workbook: Workbook, extension: String, content: (Workbook) -> Unit): File {
        val file = File.createTempFile("workbook", ".$extension").apply { deleteOnExit() }
        workbook.use {
            content(it)
            file.outputStream().use { out -> it.write(out) }
        }
        return file
    }

    private fun fill(workbook: Workbook) {
        fun style(format: String): CellStyle = workbook.createCellStyle().apply { dataFormat = workbook.createDataFormat().getFormat(format) }
        val date = style("yyyy-mm-dd")
        val time = style("yyyy-mm-dd hh:mm")
        val percent = style("0.0%")
        val thousands = style("#,##0.00")
        fun Row.number(column: Int, value: Double, style: CellStyle? = null) = createCell(column).apply { setCellValue(value); style?.let { cellStyle = it } }

        workbook.createSheet("Empty")
        workbook.createSheet("Hidden").apply { repeat(3) { createRow(it).createCell(0).setCellValue("hidden $it") } }
        val sheet = workbook.createSheet("Companies")
        // The names after an empty row, and a column without one, which is left out
        sheet.createRow(1).apply {
            listOf("Company", " Sector ", "Value", "Employees", "Share", "Founded", null, "Updated", "Active", "Mixed", "Double", "Label", "Digits", "Ratio")
                .forEachIndexed { i, name -> if (name != null) createCell(i).setCellValue(name) }
        }
        // Enough texts, in Latin and other scripts, for the shared strings of an .xls to continue over several records
        val sectors = listOf("Énergie", "Banking", "Газ", "半導体", "Health & <care>")
        for (i in 0 until 600) {
            // An empty row among them
            if (i == 300) continue
            sheet.createRow(2 + i).apply {
                createCell(0).setCellValue("  ${sectors[i % 5]} company number $i, with a name long enough ")
                createCell(1).setCellValue(sectors[i % 5])
                number(2, i * 1.37 - 100, thousands)
                number(3, (i * 17).toDouble())
                if (i % 7 != 0) number(4, i / 600.0, percent)
                createCell(5).apply { setCellValue(LocalDateTime.of(1950, 1, 1, 0, 0).plusDays(i * 40L)); cellStyle = date }
                createCell(6).setCellValue("no name")
                createCell(7).apply { setCellValue(LocalDateTime.of(2026, 1, 1, 0, 0).plusMinutes(i * 15L)); cellStyle = time }
                createCell(8).setCellValue(i % 3 == 0)
                when (i % 4) {
                    0 -> number(9, i + 0.5, percent)
                    1 -> createCell(9).setCellValue("text $i")
                    2 -> createCell(9).apply { setCellValue(LocalDateTime.of(2020, 2, 29, 0, 0)); cellStyle = date }
                    else -> createCell(9).setCellValue(true)
                }
                createCell(10).cellFormula = "D${3 + i}*2"
                createCell(11).cellFormula = "B${3 + i}&\"-\"&D${3 + i}"
                // Numbers stored as text
                createCell(12).setCellValue("${i * 3}")
                if (i % 50 == 0) createCell(13).setCellErrorValue(FormulaError.DIV0.code) else number(13, 1.0 / (i + 1))
            }
        }
        // A title above the names, which only the rows as they are show
        workbook.createSheet("Regions").apply {
            createRow(0).createCell(0).setCellValue("Regions of the companies")
            createRow(2).apply { createCell(1).setCellValue("Region"); createCell(2).setCellValue("Count") }
            createRow(3).apply { createCell(1).setCellValue("North"); number(2, 3.0) }
        }
        workbook.setSheetHidden(workbook.getSheetIndex("Hidden"), true)
        workbook.setActiveSheet(workbook.getSheetIndex("Companies"))
        workbook.setSelectedTab(workbook.getSheetIndex("Companies"))
        workbook.creationHelper.createFormulaEvaluator().evaluateAll()
    }
}
