/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.molap.csv.readCsv
import org.molap.dataframe.DataFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReadExcelTest {
    /** A table reads the same from a workbook, of either format, as from a CSV file. */
    @Test
    fun sameAsCsv() {
        val names = listOf("Company", "Country", "Sales", "Employees")
        val rows = (0 until 200).map { listOf("Company $it", if (it % 9 == 0) null else "Country ${it % 12}", if (it % 11 == 0) null else it * 12.25 - 40, it * 7) }
        val csv = DataFrame.readCsv((listOf(names) + rows).joinToString("\n", postfix = "\n") { row -> row.joinToString(",") { it?.toString() ?: "" } })
        for ((extension, workbook) in listOf("xls" to HSSFWorkbook(), "xlsx" to XSSFWorkbook())) {
            val excel = DataFrame.readExcel(TestWorkbooks.write(workbook, extension) {
                val sheet = it.createSheet("Companies")
                for ((r, row) in (listOf(names) + rows).withIndex()) {
                    val cells = sheet.createRow(r)
                    for ((c, value) in row.withIndex()) when (value) {
                        is Number -> cells.createCell(c).setCellValue(value.toDouble())
                        is String -> cells.createCell(c).setCellValue(value)
                    }
                }
            })
            assertEquals(csv.columns().toList(), excel.columns().toList(), "The same columns, .$extension")
            assertEquals(csv.rowCount, excel.rowCount, "The same rows, .$extension")
            for (column in names) {
                assertEquals(csv.getColumnClass(column), excel.getColumnClass(column), "The class of $column, .$extension")
                for (row in 0 until csv.rowCount) assertEquals(csv.getValueAt(row, column), excel.getValueAt(row, column), "$column at $row, .$extension")
            }
        }
    }

    /** The workbooks of the folders given all have columns and rows. */
    @Test
    fun workbooksGiven() {
        val workbooks = TestWorkbooks.given()
        val failures = ArrayList<String>()
        for (file in workbooks) {
            try {
                val dataFrame = DataFrame.readExcel(file)
                if (dataFrame.columnCount == 0 || dataFrame.rowCount == 0) {
                    failures.add("${file.name}: ${dataFrame.columnCount} columns, ${dataFrame.rowCount} rows")
                }
            } catch (e: Exception) {
                failures.add("${file.name}: $e")
            }
        }
        println("Read ${workbooks.size - failures.size} of ${workbooks.size} workbooks")
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }
}
