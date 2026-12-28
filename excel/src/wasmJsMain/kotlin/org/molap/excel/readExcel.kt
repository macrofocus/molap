/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.molap.convert.AutoConverter
import org.molap.convert.BasicAutoConverter
import org.molap.dataframe.DataFrame
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant

/**
 * Reads a worksheet of a Microsoft Excel workbook (.xls or .xlsx) in the browser, by the rules of the JVM reader (see
 * [readExcelWorkbook]):
 * - the worksheet is [sheetName] if given and present, else the one named "TreeMap Data", else, among the visible
 *   worksheets that are not empty, the only one, or the one returned by [chooseSheet] (given their names and the
 *   selected one; null cancels the reading with a [CancellationException]), or without [chooseSheet] the selected one;
 * - the first row that is not empty holds the column names (the columns without a name are left out), possibly
 *   followed by a row of column types (Double, Integer, String, Date, ...) of the Java applications, which is skipped;
 * - numbers become doubles (integers for a column of whole numbers, as read from CSV), dates [Instant]s, formulas their
 *   cached result; a column mixing types becomes text, and the text columns are then converted by [autoConverter]
 *   (numbers or dates stored as text);
 * - empty rows are skipped.
 */
fun DataFrame.Companion.readExcel(
    bytes: ByteArray,
    sheetName: String? = null,
    autoConverter: AutoConverter? = BasicAutoConverter(),
    chooseSheet: ((names: List<String>, selected: String?) -> String?)? = null,
): DataFrame<Int, String, Any?> = readExcelWorkbook(bytes, sheetName, autoConverter, chooseSheet)

/** The names of the visible, non-empty worksheets of a workbook, for choosing one. */
fun excelSheetNames(bytes: ByteArray): List<String> = ExcelWorkbook.read(bytes).visibleSheets().map { it.name }

/**
 * The rows of a worksheet of a workbook as they are, for the workbooks whose column names are not in their first row (a
 * title above them, several rows of headings): the values of their cells by column, numbers as doubles, dates as
 * [Instant]s, text trimmed, booleans, the cached results of formulas, null for the empty cells and rows. The worksheet is
 * [sheetName] if given and present, else chosen as by [readExcel].
 */
fun excelRows(bytes: ByteArray, sheetName: String? = null): List<List<Any?>> {
    val workbook = ExcelWorkbook.read(bytes)
    val sheet = workbook.selectSheet(sheetName, null) ?: throw IllegalArgumentException("The workbook has no worksheet with data")
    return workbook.rows(sheet)
}
