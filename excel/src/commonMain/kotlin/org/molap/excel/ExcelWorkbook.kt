/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.molap.zip.ZipReader
import org.molap.convert.AutoConverter
import org.molap.dataframe.DataFrame
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.SimpleDataFrame
import org.molap.dataframe.toColumnStore
import org.molap.importer.DataFrameReader
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.KClass
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * A Microsoft Excel workbook read in common code, without Apache POI, for the platforms other than the JVM: the Excel
 * 2007 and later workbooks (.xlsx, a zip of XML parts, [XlsxReader]) and the Excel 97-2004 ones (.xls, BIFF8 records in
 * a compound file, [XlsReader]). Only what a data frame needs is read: the worksheets, their names, whether they are
 * hidden or selected, and the values of their cells (numbers, text, booleans, errors, the cached results of the
 * formulas) with their number formats, to tell the dates and to show the numbers as text as Excel does. The worksheets
 * are chosen and turned into data frames by the rules of the POI reader of the JVM ([readExcelWorkbook]).
 *
 * @author Luc Girardin
 */
internal class ExcelWorkbook(val sheets: List<ExcelSheet>, val date1904: Boolean) {
    /** The worksheet of that name, ignoring case as Excel does, hidden or not. */
    fun sheet(name: String): ExcelSheet? = sheets.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** The visible worksheets that are not empty (at least two rows apart), as the POI reader lists them. */
    fun visibleSheets(): List<ExcelSheet> = sheets.filter { !it.hidden && it.rowSpan > 0 }

    /**
     * The worksheet [sheetName] if given and present, else the one named "TreeMap Data", else, among the visible
     * worksheets that are not empty, the only one, or the one returned by [chooseSheet] (given their names and the
     * selected one; null cancels with a [CancellationException]), or without [chooseSheet] the selected one.
     */
    fun selectSheet(sheetName: String?, chooseSheet: ((names: List<String>, selected: String?) -> String?)?): ExcelSheet? {
        if (sheetName != null) {
            sheet(sheetName)?.let { return it }
        }
        val sheets = visibleSheets()
        val selected = sheets.firstOrNull { it.selected }
        return when {
            sheets.isEmpty() -> null
            sheet("TreeMap Data") != null -> sheet("TreeMap Data")
            sheets.size == 1 -> sheets.first()
            chooseSheet != null -> {
                val name = chooseSheet(sheets.map { it.name }, selected?.name) ?: throw CancellationException("No worksheet chosen")
                sheet(name)
            }
            else -> selected ?: sheets.first()
        }
    }

    /** The value of a cell: numbers as doubles, dates as [Instant]s, text trimmed, booleans, the cached results of formulas. */
    @OptIn(ExperimentalTime::class)
    fun value(cell: ExcelCell): Any? = when (cell.type) {
        ExcelCell.BOOLEAN -> cell.number != 0.0
        ExcelCell.NUMBER -> if (cell.format.isDate && ExcelNumberFormat.isValidDate(cell.number)) {
            Instant.fromEpochMilliseconds(ExcelNumberFormat.excelDateMillis(cell.number, date1904))
        } else {
            cell.number.takeIf { it.isFinite() }
        }
        ExcelCell.STRING -> cell.string?.trim()?.takeIf { it.isNotEmpty() }
        else -> null
    }

    /** The cell as Excel shows it, for the column names and the columns of text, as POI's DataFormatter. */
    fun text(cell: ExcelCell): String? = when (cell.type) {
        ExcelCell.STRING -> cell.string?.trim()
        ExcelCell.NUMBER -> cell.format.format(cell.number, date1904)
        ExcelCell.BOOLEAN -> if (cell.number != 0.0) "TRUE" else "FALSE"
        // The error of a formula is shown as Excel does (#N/A), an error typed in a cell is not
        ExcelCell.ERROR -> if (cell.formula) cell.string else null
        else -> null
    }

    /** The values of the cells of [sheet] by row and column, as [excelRows] gives them. */
    fun rows(sheet: ExcelSheet): List<List<Any?>> {
        val rows = sheet.rows()
        val byIndex = rows.associateBy { it.index }
        val last = rows.maxOfOrNull { it.index } ?: -1
        return (0..last).map { r ->
            val row = byIndex[r]
            if (row == null || row.cells.isEmpty()) {
                emptyList()
            } else {
                val values = arrayOfNulls<Any?>(row.cells.last().column + 1)
                for (cell in row.cells) values[cell.column] = value(cell)
                values.asList()
            }
        }
    }

    /** The data frame of [sheet]: see [readExcelWorkbook]. */
    fun dataFrame(sheet: ExcelSheet, autoConverter: AutoConverter?): DataFrame<Int, String, Any?> =
        // read row by row, then held as a column store (numbers unboxed, texts in dictionaries), editable
        MutableColumnStoreDataFrame(SimpleDataFrame(WorkbookSheetReader(this, sheet.rows()), autoConverter).toColumnStore())

    companion object {
        /** Whether [bytes] start as a workbook this reader can read: a zip (.xlsx) or a compound file (.xls). */
        fun isWorkbook(bytes: ByteArray): Boolean = ZipReader.isZip(bytes) || CompoundFile.isCompoundFile(bytes)

        fun read(bytes: ByteArray): ExcelWorkbook = when {
            ZipReader.isZip(bytes) -> XlsxReader.read(bytes)
            CompoundFile.isCompoundFile(bytes) -> XlsReader.read(bytes)
            else -> throw IllegalArgumentException("Not an Excel workbook")
        }
    }
}

/**
 * A worksheet of a workbook, its rows read when asked for.
 *
 * @author Luc Girardin
 */
internal abstract class ExcelSheet(val name: String, val hidden: Boolean) {
    /** Whether the worksheet is selected (its tab active) when the workbook opens. */
    abstract val selected: Boolean

    /** The last row with something minus the first one, as POI's lastRowNum - firstRowNum (0 if it has none). */
    abstract val rowSpan: Int

    /** The rows present in the worksheet, in order, each with its cells in order. */
    abstract fun rows(): List<ExcelRow>

    override fun toString(): String = name
}

/**
 * A row present in a worksheet, with the cells present in it (some of them possibly [ExcelCell.BLANK]), in order.
 *
 * @author Luc Girardin
 */
internal class ExcelRow(val index: Int, val cells: List<ExcelCell>) {
    fun cell(column: Int): ExcelCell? {
        var low = 0
        var high = cells.size - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val c = cells[middle].column
            when {
                c < column -> low = middle + 1
                c > column -> high = middle - 1
                else -> return cells[middle]
            }
        }
        return null
    }
}

/**
 * A cell present in a worksheet: its value (or the cached result of its formula) of [type], [number] for a number or a
 * boolean (1 for true), [string] for a text or an error (#N/A), and its number [format].
 *
 * @author Luc Girardin
 */
internal class ExcelCell(
    val column: Int,
    val type: Int,
    val number: Double,
    val string: String?,
    val format: ExcelNumberFormat,
    val formula: Boolean,
) {
    override fun toString(): String = when (type) {
        NUMBER -> "$column: $number ($format)"
        BLANK -> "$column: blank"
        else -> "$column: $string"
    }

    companion object {
        const val NUMBER = 0
        const val STRING = 1
        const val BOOLEAN = 2
        const val ERROR = 3
        const val BLANK = 4

        /** The text of an error code of a cell, as Excel shows it. */
        fun errorText(code: Int): String = when (code) {
            0x00 -> "#NULL!"
            0x07 -> "#DIV/0!"
            0x0F -> "#VALUE!"
            0x17 -> "#REF!"
            0x1D -> "#NAME?"
            0x24 -> "#NUM!"
            0x2A -> "#N/A"
            else -> "#GETTING_DATA"
        }
    }
}

/** The type names of the column type row written by the Java applications, possibly followed by a "[format]". */
private val TYPE_NAMES = setOf(
    "Double", "Float", "Long", "Integer", "Short", "Byte", "BigDecimal", "Boolean", "String", "StringBuffer", "Date", "Vector", "Color",
)

private val JAVA_CLASS_NAME = Regex("([a-z_][A-Za-z0-9_]*\\.)+[A-Z][A-Za-z0-9_$]*")

private fun isTypeName(text: String): Boolean {
    val type = text.substringBefore('[').trim()
    // Other types were given by their Java class name
    return type in TYPE_NAMES || JAVA_CLASS_NAME.matches(type)
}

/** Feeds the cells of a worksheet to [SimpleDataFrame], each column with the class of its values, as the POI reader. */
private class WorkbookSheetReader(workbook: ExcelWorkbook, sheetRows: List<ExcelRow>) : DataFrameReader {
    private val names = ArrayList<String>()
    private val classes = ArrayList<KClass<*>>()
    private val rows = ArrayList<Array<Any?>>()

    init {
        val iterator = sheetRows.iterator()
        val columns = ArrayList<Int>()
        // The column names, in the first row that is not empty
        var first: ExcelRow? = null
        while (first == null && iterator.hasNext()) {
            first = iterator.next().takeIf { row -> row.cells.any { !workbook.text(it).isNullOrBlank() } }
        }
        if (first != null) {
            for (cell in first.cells) {
                val name = workbook.text(cell)
                if (!name.isNullOrBlank()) {
                    names.add(name)
                    columns.add(cell.column)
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
                val cell = row.cell(column) ?: continue
                values[i] = workbook.value(cell)
                asText[i] = if (values[i] == null) null else workbook.text(cell)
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

/**
 * Reads a worksheet of a Microsoft Excel workbook (.xls or .xlsx) in common code, without Apache POI, by the rules of the
 * POI reader of the JVM (the ExcelDataSource and ExcelXTableModel of the Java applications):
 * - the worksheet is [sheetName] if given and present, else the one named "TreeMap Data", else, among the visible
 *   worksheets that are not empty, the only one, or the one returned by [chooseSheet] (given their names and the
 *   selected one; null cancels the reading with a [CancellationException]), or without [chooseSheet] the selected one;
 * - the first row that is not empty holds the column names (the columns without a name are left out), possibly
 *   followed by a row of column types (Double, Integer, String, Date, ...) of the Java applications, which is skipped;
 * - numbers become doubles (integers for a column of whole numbers, as read from CSV), dates [Instant]s (the date and
 *   time of the workbook at UTC), formulas their cached result; a column mixing types becomes text, as Excel shows it,
 *   and the text columns are then converted by [autoConverter] (numbers or dates stored as text);
 * - empty rows are skipped.
 */
internal fun readExcelWorkbook(
    bytes: ByteArray,
    sheetName: String?,
    autoConverter: AutoConverter?,
    chooseSheet: ((names: List<String>, selected: String?) -> String?)?,
): DataFrame<Int, String, Any?> {
    val workbook = ExcelWorkbook.read(bytes)
    val sheet = workbook.selectSheet(sheetName, chooseSheet) ?: throw IllegalArgumentException("The workbook has no worksheet with data")
    return workbook.dataFrame(sheet, autoConverter)
}
