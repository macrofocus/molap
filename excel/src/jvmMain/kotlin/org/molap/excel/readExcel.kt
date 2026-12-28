/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.apache.poi.ss.usermodel.Cell
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.DataFormatter
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.molap.convert.AutoConverter
import org.molap.convert.BasicAutoConverter
import org.molap.dataframe.DataFrame
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.SimpleDataFrame
import org.molap.dataframe.toColumnStore
import org.molap.importer.DataFrameReader
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlin.reflect.KClass
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Reads a worksheet of a Microsoft Excel workbook (.xls or .xlsx), as the ExcelDataSource and ExcelXTableModel of the
 * Java applications:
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
@JvmOverloads
fun DataFrame.Companion.readExcel(
    input: InputStream,
    sheetName: String? = null,
    autoConverter: AutoConverter? = BasicAutoConverter(),
    chooseSheet: ((names: List<String>, selected: String?) -> String?)? = null,
): DataFrame<Int, String, Any?> = WorkbookFactory.create(input).use { workbook ->
    val sheet = selectSheet(workbook, sheetName, chooseSheet) ?: throw IllegalArgumentException("The workbook has no worksheet with data")
    // read row by row, then held as a column store (numbers unboxed, texts in dictionaries), editable as before
    MutableColumnStoreDataFrame(SimpleDataFrame(SheetReader(sheet), autoConverter).toColumnStore())
}

/** Reads a sheet of an Excel [file], as [readExcel] of a stream. */
@JvmOverloads
fun DataFrame.Companion.readExcel(
    file: File,
    sheetName: String? = null,
    autoConverter: AutoConverter? = BasicAutoConverter(),
    chooseSheet: ((names: List<String>, selected: String?) -> String?)? = null,
): DataFrame<Int, String, Any?> = file.inputStream().buffered().use { readExcel(it, sheetName, autoConverter, chooseSheet) }

/**
 * The rows of a worksheet of a workbook as they are, for the workbooks whose column names are not in their first row (a
 * title above them, several rows of headings): the values of their cells by column, numbers as doubles, dates as
 * [Instant]s, text trimmed, booleans, the cached results of formulas, null for the empty cells and rows. The worksheet is
 * [sheetName] if given and present, else chosen as by [readExcel].
 */
fun excelRows(file: File, sheetName: String? = null): List<List<Any?>> = file.inputStream().buffered().use { input ->
    WorkbookFactory.create(input).use { workbook ->
        val sheet = selectSheet(workbook, sheetName, null) ?: throw IllegalArgumentException("The workbook has no worksheet with data")
        (0..sheet.lastRowNum).map { r ->
            val row = sheet.getRow(r)
            if (row == null) emptyList() else (0 until maxOf(0, row.lastCellNum.toInt())).map { c -> row.getCell(c)?.let { cellValue(it, it.cellType) } }
        }
    }
}

/** The value of a cell, as [readExcel] and [excelRows] read it. */
@OptIn(ExperimentalTime::class)
private fun cellValue(cell: Cell, type: CellType): Any? = when (type) {
    CellType.BOOLEAN -> cell.booleanCellValue
    CellType.NUMERIC -> if (DateUtil.isCellDateFormatted(cell)) {
        Instant.fromEpochMilliseconds(cell.dateCellValue.time)
    } else {
        cell.numericCellValue.takeIf { it.isFinite() }
    }
    CellType.STRING -> cell.richStringCellValue.string?.trim()?.takeIf { it.isNotEmpty() }
    CellType.FORMULA -> cellValue(cell, cell.cachedFormulaResultType)
    else -> null
}

/** The names of the visible, non-empty worksheets of a workbook, for choosing one. */
fun excelSheetNames(input: InputStream): List<String> = WorkbookFactory.create(input).use { workbook ->
    visibleSheets(workbook).map { it.sheetName }
}

private fun visibleSheets(workbook: Workbook): List<Sheet> = (0 until workbook.numberOfSheets)
    .filter { !workbook.isSheetHidden(it) && !workbook.isSheetVeryHidden(it) }
    .map { workbook.getSheetAt(it) }
    .filter { it.lastRowNum - it.firstRowNum > 0 }

private fun selectSheet(workbook: Workbook, sheetName: String?, chooseSheet: ((List<String>, String?) -> String?)?): Sheet? {
    if (sheetName != null) {
        workbook.getSheet(sheetName)?.let { return it }
    }
    val sheets = visibleSheets(workbook)
    val selected = sheets.firstOrNull { it.isSelected }
    return when {
        sheets.isEmpty() -> null
        workbook.getSheet("TreeMap Data") != null -> workbook.getSheet("TreeMap Data")
        sheets.size == 1 -> sheets.first()
        chooseSheet != null -> {
            val name = chooseSheet(sheets.map { it.sheetName }, selected?.sheetName) ?: throw CancellationException("No worksheet chosen")
            workbook.getSheet(name)
        }
        else -> selected ?: sheets.first()
    }
}

/** The type names of the column type row written by the Java applications, possibly followed by a "[format]". */
private val TYPE_NAMES = setOf(
    "Double", "Float", "Long", "Integer", "Short", "Byte", "BigDecimal", "Boolean", "String", "StringBuffer", "Date", "Vector", "Color",
)

private fun isTypeName(text: String): Boolean {
    val type = text.substringBefore('[').trim()
    // Other types were given by their Java class name
    return type in TYPE_NAMES || Regex("([a-z_][A-Za-z0-9_]*\\.)+[A-Z][A-Za-z0-9_$]*").matches(type)
}

/** Feeds the cells of a worksheet to [SimpleDataFrame], each column with the class of its values. */
@OptIn(ExperimentalTime::class)
private class SheetReader(sheet: Sheet) : DataFrameReader {
    private val formatter = DataFormatter(Locale.ENGLISH, true)
    private val names = ArrayList<String>()
    private val classes = ArrayList<KClass<*>>()
    private val rows = ArrayList<Array<Any?>>()

    init {
        val iterator = sheet.iterator()
        val columns = ArrayList<Int>()
        // The column names, in the first row that is not empty
        var first: org.apache.poi.ss.usermodel.Row? = null
        while (first == null && iterator.hasNext()) {
            first = iterator.next().takeIf { row -> row.any { !text(it).isNullOrBlank() } }
        }
        if (first != null) {
            for (cell in first) {
                val name = text(cell)
                if (!name.isNullOrBlank()) {
                    names.add(name)
                    columns.add(cell.columnIndex)
                }
            }
        }
        var typeRowChecked = false
        val texts = ArrayList<Array<String?>>()
        while (iterator.hasNext()) {
            val row = iterator.next()
            val values = arrayOfNulls<Any?>(columns.size)
            val asText = arrayOfNulls<String?>(columns.size)
            for ((i, column) in columns.withIndex()) {
                val cell = row.getCell(column) ?: continue
                values[i] = value(cell, cell.cellType)
                asText[i] = if (values[i] == null) null else text(cell)
            }
            if (!typeRowChecked) {
                typeRowChecked = true
                val tokens = asText.filterNotNull()
                if (tokens.isNotEmpty() && values.all { it == null || it is String } && tokens.all { isTypeName(it) }) {
                    continue
                }
            }
            if (values.any { it != null }) {
                rows.add(values)
                texts.add(asText)
            }
        }

        // A column of values of one class keeps them, a column mixing classes becomes text
        for (i in columns.indices) {
            val valueClasses = rows.mapNotNull { it[i]?.let { value -> value::class } }.toSet()
            if (valueClasses == setOf(Double::class) && rows.all { isWholeInt(it[i]) }) {
                classes.add(Int::class)
                for (row in rows) {
                    row[i] = (row[i] as Double?)?.toInt()
                }
            } else if (valueClasses.size == 1) {
                classes.add(valueClasses.first())
            } else {
                classes.add(String::class)
                for ((r, row) in rows.withIndex()) {
                    row[i] = texts[r][i]
                }
            }
        }
    }

    private fun isWholeInt(value: Any?): Boolean =
        value == null || value is Double && value == kotlin.math.floor(value) && value >= Int.MIN_VALUE && value <= Int.MAX_VALUE

    private fun value(cell: Cell, type: CellType): Any? = cellValue(cell, type)

    /** The cell as shown by Excel, for the names and the text columns. */
    private fun text(cell: Cell): String? = when (cell.cellType) {
        CellType.STRING -> cell.richStringCellValue.string?.trim()
        CellType.FORMULA -> if (cell.cachedFormulaResultType == CellType.STRING) cell.richStringCellValue.string?.trim() else formatter.formatCellValue(cell)
        CellType.BLANK, CellType.ERROR -> null
        else -> formatter.formatCellValue(cell)
    }

    override val columnCount: Int
        get() = names.size

    override fun getColumnName(column: Int): Any? = names[column]

    override fun getClass(column: Int): KClass<*> = classes[column]

    override val rowCount: Int = -1

    override var row: Int = -1
        private set

    override var column: Int = -1
        private set

    override fun nextRow() {
        row++
        column = -1
    }

    override fun nextColumn(): Any? {
        column++
        return rows[row][column]
    }

    override fun hasMoreRow(): Boolean = row + 1 < rows.size

    override fun hasMoreColumn(): Boolean = row in rows.indices && column + 1 < columnCount

    override fun close() {
    }

    override val lineNumber: Int
        get() = -1

    override val isHasClassHeader: Boolean
        get() = false
}
