/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.apache.poi.util.LocaleUtil
import org.molap.convert.BasicAutoConverter
import org.molap.dataframe.DataFrame
import java.io.File
import java.util.TimeZone
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertTrue

/** The workbooks read in common code ([ExcelWorkbook], the reader of the browser) as Apache POI reads them on the JVM. */
class ExcelWorkbookTest {
    // POI reads the dates at the time zone of the user, the common reader at UTC
    @BeforeTest
    fun utc() = LocaleUtil.setUserTimeZone(TimeZone.getTimeZone("UTC"))

    @AfterTest
    fun reset() = LocaleUtil.resetUserTimeZone()

    /** The same worksheets, columns, classes and values. */
    @Test
    fun sameAsPoi() = checkSameAsPoi(TestWorkbooks.made())

    @Test
    fun sameAsPoiForWorkbooksGiven() = checkSameAsPoi(TestWorkbooks.given())

    /** The rows as they are ([excelRows]), of the workbooks whose column names are not in their first row. */
    @Test
    fun sameRowsAsPoi() = checkSameRowsAsPoi(TestWorkbooks.made())

    @Test
    fun sameRowsAsPoiForWorkbooksGiven() = checkSameRowsAsPoi(TestWorkbooks.given().filter { it.length() < 1_000_000 })

    private fun checkSameAsPoi(workbooks: List<File>) {
        val failures = ArrayList<String>()
        var poiTime = 0L
        var commonTime = 0L
        for (file in workbooks) {
            try {
                var start = System.nanoTime()
                val poiNames = file.inputStream().buffered().use { excelSheetNames(it) }
                val poi = DataFrame.readExcel(file)
                poiTime += System.nanoTime() - start
                start = System.nanoTime()
                val bytes = file.readBytes()
                val commonNames = ExcelWorkbook.read(bytes).visibleSheets().map { it.name }
                val common = readExcelWorkbook(bytes, null, BasicAutoConverter(), null)
                commonTime += System.nanoTime() - start
                val differences = differences(poi, common)
                if (poiNames != commonNames) differences.add(0, "worksheets $poiNames / $commonNames")
                if (differences.isNotEmpty()) failures.add("$file: ${differences.take(5).joinToString("; ")}${if (differences.size > 5) " (${differences.size} in all)" else ""}")
            } catch (e: Exception) {
                failures.add("$file: $e")
            }
        }
        println("Read ${workbooks.size - failures.size} of ${workbooks.size} workbooks as POI; POI ${poiTime / 1_000_000} ms, common ${commonTime / 1_000_000} ms")
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private fun checkSameRowsAsPoi(workbooks: List<File>) {
        val failures = ArrayList<String>()
        for (file in workbooks) {
            val poi = excelRows(file)
            val bytes = file.readBytes()
            val workbook = ExcelWorkbook.read(bytes)
            val common = workbook.rows(workbook.selectSheet(null, null)!!)
            if (poi != common) {
                val row = poi.indices.firstOrNull { poi[it] != common.getOrNull(it) } ?: poi.size
                failures.add("${file.name}: row $row ${poi.getOrNull(row)} / ${common.getOrNull(row)}")
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    private fun differences(poi: DataFrame<Int, String, Any?>, common: DataFrame<Int, String, Any?>): MutableList<String> {
        val differences = ArrayList<String>()
        val columns = poi.columns().toList()
        if (columns != common.columns().toList()) {
            differences.add("columns $columns / ${common.columns().toList()}")
            return differences
        }
        if (poi.rowCount != common.rowCount) differences.add("rows ${poi.rowCount} / ${common.rowCount}")
        for (column in columns) {
            if (poi.getColumnClass(column) != common.getColumnClass(column)) {
                differences.add("$column: ${poi.getColumnClass(column).simpleName} / ${common.getColumnClass(column).simpleName}")
                continue
            }
            for (row in 0 until minOf(poi.rowCount, common.rowCount)) {
                val a = poi.getValueAt(row, column)
                val b = common.getValueAt(row, column)
                if (a != b) {
                    differences.add("$column at $row: $a / $b")
                    break
                }
            }
        }
        return differences
    }
}
