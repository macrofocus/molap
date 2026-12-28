/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.exporter

import org.molap.io.ByteArraySink
import org.molap.parquet.PlatformValues
import org.molap.zip.ZipWriter
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.molap.dataframe.DataFrame
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * A data frame as an Excel workbook (.xlsx) of one worksheet, written as SpreadsheetML in common code, without Apache
 * POI: in the browser (JS, WASM) as on the JVM. The labels of the columns in a first row, bold, frozen and with an
 * autofilter; then a row per row:
 * - numbers as numbers (NaN and the infinities left empty), in the number format of their column if it has one;
 * - booleans as booleans;
 * - dates ([LocalDate]), dates and times ([LocalDateTime], [Instant] in a time zone) and times ([LocalTime]) as Excel's
 *   dates, in the format of their column or else `yyyy-mm-dd`, `yyyy-mm-dd hh:mm:ss`, `hh:mm:ss` (the dates before 1900,
 *   which Excel cannot hold, as their text);
 * - anything else as its text, in the table of shared strings (the values of a category written once), without the
 *   characters XML cannot hold, cut at the 32,767 characters of a cell;
 * - null empty;
 * - the web addresses (http and https) of the columns asked as hyperlinks, up to the 65,530 of a worksheet.
 *
 * The widths of the columns are estimated from their labels and the texts of their first rows. The parts of the
 * workbook are compressed (DEFLATE), the whole in memory: a worksheet holds [MAX_ROWS] rows of data at most.
 *
 * On the JVM, writeExcel of molap-excel writes with Apache POI, streaming larger tables.
 *
 * @author Luc Girardin
 */
object DataFrameXlsx {
    /** The rows of data of a worksheet, under its header. */
    const val MAX_ROWS = 1_048_575

    /** The columns of a worksheet. */
    const val MAX_COLUMNS = 16_384

    /** The hyperlinks of a worksheet. */
    const val MAX_HYPERLINKS = 65_530

    /** The characters of a cell. */
    const val MAX_TEXT = 32_767

    /** The MIME type of the workbooks. */
    const val MIME_TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

    /** The formats of the dates, of the dates with their time and of the times, when their columns have none. */
    const val DATE_FORMAT = "yyyy-mm-dd"
    /** The format of the dates with their time, when their column has none. */
    const val DATE_TIME_FORMAT = "yyyy-mm-dd hh:mm:ss"
    /** The format of the times, when their column has none. */
    const val TIME_FORMAT = "hh:mm:ss"

    /**
     * The workbook of [dataFrame].
     *
     * @param columns the columns written, in their order (all by default)
     * @param rows the rows written, in their order (all by default); iterated more than once
     * @param labels the label of a column in the header, its name by default (null)
     * @param formats the Excel number format of a column ("#,##0.00", "0.0%", "dd.mm.yyyy"), of its numbers and dates;
     *   null for General (or the default formats of the dates). See [formatCode] for the patterns of DecimalFormat.
     * @param sheetName the name of the worksheet (cleaned by [sheetName])
     * @param hyperlinks whether the http and https addresses of a column are hyperlinks
     * @param timeZone the zone in which the [Instant]s are written (Excel's dates have none)
     * @param compressionLevel the DEFLATE level of the parts, 1 (fastest) to 9 (smallest); 0 to store them
     */
    fun <R, C> write(
        dataFrame: DataFrame<R, C, *>,
        columns: List<C>? = null,
        rows: Iterable<R>? = null,
        labels: (C) -> String? = { null },
        formats: (C) -> String? = { null },
        sheetName: String = "Data",
        hyperlinks: (C) -> Boolean = { false },
        timeZone: TimeZone = TimeZone.UTC,
        compressionLevel: Int = 6,
    ): ByteArray {
        val shown = columns ?: dataFrame.columns().toList()
        val written = rows ?: dataFrame.rows()
        val rowCount = if (rows == null) dataFrame.rowCount else if (rows is Collection<*>) rows.size else rows.count()
        require(rowCount <= MAX_ROWS) { "An Excel worksheet holds $MAX_ROWS rows at most, not $rowCount" }
        require(shown.size <= MAX_COLUMNS) { "An Excel worksheet holds $MAX_COLUMNS columns at most, not ${shown.size}" }
        @Suppress("UNCHECKED_CAST")
        val frame = dataFrame as DataFrame<R, C, Any?>
        val writer = Writer(
            frame, shown, written, rowCount,
            shown.map { labels(it) ?: frame.getColumnName(it) ?: it.toString() },
            shown.map { formats(it)?.takeIf { code -> code.isNotBlank() } },
            sheetName(sheetName), BooleanArray(shown.size) { hyperlinks(shown[it]) }, timeZone,
        )
        return writer.write(compressionLevel)
    }

    /**
     * The Excel number format of the DecimalFormat [pattern] ("#,##0.00", "0.0%", "'CHF' #,##0.-",
     * "#,##0.00;(#,##0.00)"): the digits, grouping, decimals, percent and negative subpattern as they are, the scientific
     * notation with Excel's sign of the exponent (`0.##E0` as `0.##E+0`), the literal text in double quotes when Excel
     * would read it otherwise (the letters, which it takes for parts of dates). Excel has no per mille (‰, kept as text,
     * the number not multiplied) nor currency of the locale (¤, kept as text), and shows a decimal point after the
     * whole numbers of a pattern without minimum decimals (`0.##` shows "5." where DecimalFormat shows "5").
     */
    fun formatCode(pattern: String): String {
        val out = StringBuilder()
        val quoted = StringBuilder()
        fun flush() {
            if (quoted.isEmpty()) return
            out.append('"').append(quoted).append('"')
            quoted.clear()
        }
        fun literal(c: Char) {
            when (c) {
                in EXCEL_LITERALS -> { flush(); out.append(c) }
                '"' -> { flush(); out.append("\\\"") }
                else -> quoted.append(c)
            }
        }
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            when {
                c == '\'' -> {
                    if (i + 1 < pattern.length && pattern[i + 1] == '\'') {
                        literal('\'')
                        i += 2
                        continue
                    }
                    // Quoted text, '' within it a quote
                    var j = i + 1
                    while (j < pattern.length) {
                        if (pattern[j] == '\'') {
                            if (j + 1 < pattern.length && pattern[j + 1] == '\'') {
                                literal('\'')
                                j += 2
                                continue
                            }
                            break
                        }
                        literal(pattern[j])
                        j++
                    }
                    i = j + 1
                    continue
                }
                c == '0' || c == '#' || c == '.' || c == ',' || c == ';' || c == '%' -> { flush(); out.append(c) }
                c == 'E' -> { flush(); out.append("E+") }
                else -> literal(c)
            }
            i++
        }
        flush()
        return out.toString()
    }

    /** The reference of the cell at [row] and [column] (from 0): A1, B7, AA10. */
    fun cellReference(row: Int, column: Int): String = columnName(column) + (row + 1)

    /** The name of the column [column] (from 0): A, Z, AA, XFD. */
    fun columnName(column: Int): String {
        var n = column + 1
        val name = StringBuilder()
        while (n > 0) {
            val m = (n - 1) % 26
            name.insert(0, 'A' + m)
            n = (n - 1) / 26
        }
        return name.toString()
    }

    /** [x] as Excel reads it: whole numbers without decimals, the others as the shortest text giving them back. */
    fun number(x: Double): String {
        if (x == floor(x) && abs(x) < 1e15) return x.toLong().toString()
        return x.toString()
    }

    /** A name Excel accepts for a sheet: at most 31 characters, none of : \ / ? * [ ], not empty. */
    fun sheetName(name: String): String {
        val cleaned = name.replace(Regex("[:\\\\/?*\\[\\]]"), " ").trim().trim('\'')
        // At most 31 characters, a surrogate pair not cut, not ending with an apostrophe either once cut
        var cut = cleaned.take(31)
        if (cut.isNotEmpty() && cut.last().isHighSurrogate()) cut = cut.dropLast(1)
        return cut.trimEnd('\'').ifEmpty { "Sheet1" }
    }

    /**
     * [text] for XML: & < > " escaped, the characters XML 1.0 cannot hold removed (the control characters but tab, line
     * feed and carriage return, lone surrogates, U+FFFE and U+FFFF).
     */
    fun escape(text: String): String {
        val out = StringBuilder(text.length + 16)
        appendEscaped(out, text)
        return out.toString()
    }

    /**
     * [text] as Excel reads the texts of its cells, which it decodes from _xHHHH_: a carriage return as _x000D_ (XML
     * would read it as a line feed), the underscore of a text that looks like such an escape as _x005F_.
     */
    internal fun excelText(text: String): String {
        if ('\r' !in text && "_x" !in text) return text
        val out = StringBuilder(text.length + 16)
        for ((i, c) in text.withIndex()) {
            when {
                c == '\r' -> out.append("_x000D_")
                c == '_' && isEscapeAt(text, i) -> out.append("_x005F_")
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    private fun isEscapeAt(text: String, i: Int): Boolean =
        i + 6 < text.length && text[i + 1] == 'x' && text[i + 6] == '_' && (i + 2..i + 5).all { text[it].isHexDigit() }

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    internal fun appendEscaped(out: StringBuilder, text: String) {
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when {
                c == '&' -> out.append("&amp;")
                c == '<' -> out.append("&lt;")
                c == '>' -> out.append("&gt;")
                c == '"' -> out.append("&quot;")
                c < ' ' -> if (c == '\t' || c == '\n' || c == '\r') out.append(c)
                c.isHighSurrogate() -> if (i + 1 < n && text[i + 1].isLowSurrogate()) {
                    out.append(c).append(text[i + 1])
                    i++
                }
                c.isLowSurrogate() -> {}
                c == '\uFFFE' || c == '\uFFFF' -> {}
                else -> out.append(c)
            }
            i++
        }
    }

    /** The characters Excel shows as themselves in a number format, without quotes. */
    private const val EXCEL_LITERALS = "\$-+/():!^&'~{}<>= "

    private const val XML_HEADER = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
    private const val MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val RELATIONSHIPS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val PACKAGE_RELATIONSHIPS = "http://schemas.openxmlformats.org/package/2006/relationships"

    /** The rows whose texts give the widths of the columns. */
    private const val SAMPLE = 1000

    /** 1 March 1900, from which Excel counts the days rightly (it takes 1900 for a leap year). */
    private val MARCH_1900 = LocalDate(1900, 3, 1).toEpochDays()
    private val JANUARY_1900 = LocalDate(1900, 1, 1).toEpochDays()

    /** 31 December 9999, Excel's last day. */
    private val LAST_DAY = LocalDate(9999, 12, 31).toEpochDays()

    /** The days from 30 December 1899, Excel's day 0, to 1 January 1970. */
    private const val EPOCH = 25569L

    private class Writer<R, C>(
        val frame: DataFrame<R, C, Any?>,
        val columns: List<C>,
        val rows: Iterable<R>,
        val rowCount: Int,
        val labels: List<String>,
        val formats: List<String?>,
        val sheetName: String,
        val hyperlinks: BooleanArray,
        val timeZone: TimeZone,
    ) {
        private val styles = Styles()
        private val columnNames = Array(columns.size) { columnName(it) }
        private val sharedStrings = LinkedHashMap<String, Int>()
        private var sharedStringCount = 0
        private val links = ArrayList<Pair<String, Int>>() // the cell and the relationship of its link
        private val linkTargets = LinkedHashMap<String, Int>()

        /** The styles of the cells of each column: its numbers, dates, dates with time and times. */
        private val numberStyles = IntArray(columns.size) { -1 }
        private val dateStyles = IntArray(columns.size) { -1 }
        private val dateTimeStyles = IntArray(columns.size) { -1 }
        private val timeStyles = IntArray(columns.size) { -1 }

        fun write(level: Int): ByteArray {
            val sheet = sheet()
            val sink = ByteArraySink()
            ZipWriter(sink).use { zip ->
                zip.add("[Content_Types].xml", contentTypes().encodeToByteArray())
                zip.add("_rels/.rels", ROOT_RELS.encodeToByteArray())
                zip.add("docProps/app.xml", APP.encodeToByteArray())
                zip.add("xl/workbook.xml", workbook().encodeToByteArray())
                zip.add("xl/_rels/workbook.xml.rels", WORKBOOK_RELS.encodeToByteArray())
                zip.addDeflated("xl/styles.xml", styles.xml().encodeToByteArray(), level)
                zip.addDeflated("xl/sharedStrings.xml", sharedStringsXml(), level)
                zip.addDeflated("xl/worksheets/sheet1.xml", sheet, level)
                if (linkTargets.isNotEmpty()) zip.addDeflated("xl/worksheets/_rels/sheet1.xml.rels", sheetRels().encodeToByteArray(), level)
                zip.finish()
            }
            return sink.toByteArray()
        }

        private fun sheet(): ByteArray {
            val out = Utf8Builder()
            val lastColumn = max(0, columns.size - 1)
            val lastRef = cellReference(rowCount, lastColumn)
            out.append(XML_HEADER)
            out.append("<worksheet xmlns=\"$MAIN\" xmlns:r=\"$RELATIONSHIPS\">")
            out.append("<dimension ref=\"A1:").append(lastRef).append("\"/>")
            // The header frozen
            out.append("<sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>")
            out.append("<selection pane=\"bottomLeft\" activeCell=\"A2\" sqref=\"A2\"/></sheetView></sheetViews>")
            out.append("<sheetFormatPr defaultRowHeight=\"15\"/>")
            if (columns.isNotEmpty()) {
                out.append("<cols>")
                for ((c, width) in widths().withIndex()) {
                    out.append("<col min=\"").append((c + 1).toString()).append("\" max=\"").append((c + 1).toString())
                        .append("\" width=\"").append(width.toString()).append("\" customWidth=\"1\"/>")
                }
                out.append("</cols>")
            }
            out.append("<sheetData>")
            // The header
            out.append("<row r=\"1\">")
            val header = styles.xf(font = Styles.BOLD, format = 0)
            for ((c, label) in labels.withIndex()) {
                out.append("<c r=\"").append(ref(0, c)).append("\" s=\"").append(header.toString()).append("\" t=\"s\"><v>")
                    .append(shared(label.take(MAX_TEXT)).toString()).append("</v></c>")
            }
            out.append("</row>")
            var r = 1
            for (row in rows) {
                if (r > rowCount) break
                out.append("<row r=\"").append((r + 1).toString()).append("\">")
                for ((c, column) in columns.withIndex()) cell(out, r, c, frame.getValueAt(row, column))
                out.append("</row>")
                r++
            }
            out.append("</sheetData>")
            if (columns.isNotEmpty()) out.append("<autoFilter ref=\"A1:").append(cellReference(r - 1, lastColumn)).append("\"/>")
            if (links.isNotEmpty()) {
                out.append("<hyperlinks>")
                for ((ref, id) in links) out.append("<hyperlink ref=\"").append(ref).append("\" r:id=\"rId").append(id.toString()).append("\"/>")
                out.append("</hyperlinks>")
            }
            out.append("<pageMargins left=\"0.7\" right=\"0.7\" top=\"0.75\" bottom=\"0.75\" header=\"0.3\" footer=\"0.3\"/>")
            out.append("</worksheet>")
            return out.toByteArray()
        }

        private fun cell(out: Utf8Builder, r: Int, c: Int, value: Any?) {
            when (value) {
                null -> return
                is Double -> numberCell(out, r, c, value)
                is Float -> numberCell(out, r, c, if (value.isFinite()) value.toString().toDouble() else Double.NaN)
                is Number -> numberCell(out, r, c, value.toDouble())
                is Boolean -> out.append("<c r=\"").append(ref(r, c)).append("\" t=\"b\"><v>").append(if (value) "1" else "0").append("</v></c>")
                is LocalDate -> {
                    val serial = serial(value) ?: return textCell(out, r, c, value.toString())
                    dateCell(out, r, c, serial.toDouble(), dateStyle(c))
                }
                is LocalDateTime -> {
                    val serial = serial(value.date) ?: return textCell(out, r, c, value.toString())
                    dateCell(out, r, c, serial + fraction(value.time), dateTimeStyle(c))
                }
                is Instant -> {
                    val local = value.toLocalDateTime(timeZone)
                    val serial = serial(local.date) ?: return textCell(out, r, c, value.toString())
                    dateCell(out, r, c, serial + fraction(local.time), dateTimeStyle(c))
                }
                is LocalTime -> dateCell(out, r, c, fraction(value), timeStyle(c))
                is String -> textCell(out, r, c, value)
                else -> {
                    // On the JVM, java.util.Date (JDBC), the java.time types, URLs… as their common equivalents
                    val common = PlatformValues.commonValue(value)
                    if (common !== value) cell(out, r, c, common) else textCell(out, r, c, DelimitedDataFrameWriter.valueToString(value))
                }
            }
        }

        private fun ref(r: Int, c: Int): String = columnNames[c] + (r + 1)

        private fun numberCell(out: Utf8Builder, r: Int, c: Int, x: Double) {
            if (!x.isFinite()) return
            out.append("<c r=\"").append(ref(r, c)).append('"')
            val style = numberStyle(c)
            if (style != 0) out.append(" s=\"").append(style.toString()).append('"')
            out.append("><v>").append(number(x)).append("</v></c>")
        }

        private fun dateCell(out: Utf8Builder, r: Int, c: Int, serial: Double, style: Int) {
            out.append("<c r=\"").append(ref(r, c)).append("\" s=\"").append(style.toString()).append("\"><v>")
                .append(number(serial)).append("</v></c>")
        }

        private fun textCell(out: Utf8Builder, r: Int, c: Int, value: String) {
            val text = if (value.length > MAX_TEXT) value.take(MAX_TEXT) else value
            val ref = ref(r, c)
            out.append("<c r=\"").append(ref).append('"')
            if (hyperlinks[c] && links.size < MAX_HYPERLINKS && isLink(text) && (text in linkTargets || uri(text).length <= MAX_LINK)) {
                val id = linkTargets.getOrPut(text) { linkTargets.size + 1 }
                links.add(ref to id)
                out.append(" s=\"").append(styles.xf(font = Styles.LINK, format = 0).toString()).append('"')
            }
            out.append(" t=\"s\"><v>").append(shared(text).toString()).append("</v></c>")
        }

        private fun shared(text: String): Int {
            sharedStringCount++
            return sharedStrings.getOrPut(text) { sharedStrings.size }
        }

        private fun numberStyle(c: Int): Int {
            if (numberStyles[c] < 0) numberStyles[c] = formats[c]?.let { styles.xf(Styles.REGULAR, styles.format(it)) } ?: 0
            return numberStyles[c]
        }

        private fun dateStyle(c: Int): Int {
            if (dateStyles[c] < 0) dateStyles[c] = styles.xf(Styles.REGULAR, styles.format(formats[c] ?: DATE_FORMAT))
            return dateStyles[c]
        }

        private fun dateTimeStyle(c: Int): Int {
            if (dateTimeStyles[c] < 0) dateTimeStyles[c] = styles.xf(Styles.REGULAR, styles.format(formats[c] ?: DATE_TIME_FORMAT))
            return dateTimeStyles[c]
        }

        private fun timeStyle(c: Int): Int {
            if (timeStyles[c] < 0) timeStyles[c] = styles.xf(Styles.REGULAR, styles.format(formats[c] ?: TIME_FORMAT))
            return timeStyles[c]
        }

        /** The widths of the columns in characters, from their labels and the values of the first rows. */
        private fun widths(): List<Double> {
            val longest = IntArray(columns.size) { c -> (labels[c].length * 1.1).roundToInt() + 3 } // bold, the filter button
            var n = 0
            for (row in rows) {
                if (n++ >= min(SAMPLE, rowCount)) break
                for ((c, column) in columns.withIndex()) {
                    longest[c] = max(longest[c], length(frame.getValueAt(row, column), formats[c]))
                }
            }
            return longest.map { (min(60.0, max(6.0, it * 1.1 + 1.0)) * 100).roundToInt() / 100.0 }
        }

        /** About the length of [value] as Excel shows it. */
        private fun length(value: Any?, format: String?): Int = when (value) {
            null -> 0
            is Boolean -> 5
            is Number -> {
                val x = value.toDouble()
                if (!x.isFinite()) 0
                else if (format == null) min(11, number(x).length)
                else {
                    // The integer digits with their grouping, the decimals of the format, its other characters
                    val integer = abs(x).let { if (it < 1) 1 else floor(kotlin.math.log10(it)).toInt() + 1 }
                    val grouping = if (',' in format) (integer - 1) / 3 else 0
                    val section = format.substringBefore(';')
                    val decimals = section.substringAfter('.', "").count { it == '0' || it == '#' }
                    val extra = section.count { it != '0' && it != '#' && it != ',' && it != '"' && it != '\\' }
                    val percent = if ('%' in section) 2 else 0
                    (if (x < 0) 1 else 0) + integer + grouping + decimals + extra + percent
                }
            }
            is LocalDate -> format?.length ?: DATE_FORMAT.length
            is LocalDateTime, is Instant -> format?.length ?: DATE_TIME_FORMAT.length
            is LocalTime -> format?.length ?: TIME_FORMAT.length
            !is String -> PlatformValues.commonValue(value).let { common ->
                if (common !== value) length(common, format) else length(DelimitedDataFrameWriter.valueToString(value), format)
            }
            else -> {
                val text = value
                // The longest line of a text of several
                if ('\n' in text) text.split('\n').maxOf { it.length } else text.length
            }
        }

        /** The Excel day of [date]; null before 1900 or after 9999. */
        private fun serial(date: LocalDate): Long? {
            val days = date.toEpochDays()
            return when {
                days > LAST_DAY -> null
                days >= MARCH_1900 -> days + EPOCH
                // Excel's 29 February 1900 between them
                days >= JANUARY_1900 -> days + EPOCH - 1
                else -> null
            }
        }

        /** The part of the day of [time]. */
        private fun fraction(time: LocalTime): Double {
            val millis = time.toMillisecondOfDay()
            return millis / 86_400_000.0
        }

        private fun sharedStringsXml(): ByteArray {
            val out = Utf8Builder()
            out.append(XML_HEADER)
            out.append("<sst xmlns=\"$MAIN\" count=\"").append(sharedStringCount.toString()).append("\" uniqueCount=\"")
                .append(sharedStrings.size.toString()).append("\">")
            for (text in sharedStrings.keys) {
                out.append("<si><t")
                if (text.isNotEmpty() && (text[0].isWhitespace() || text[text.length - 1].isWhitespace())) out.append(" xml:space=\"preserve\"")
                out.append('>')
                out.appendText(excelText(text))
                out.append("</t></si>")
            }
            out.append("</sst>")
            return out.toByteArray()
        }

        private fun sheetRels(): String {
            val out = StringBuilder(XML_HEADER)
            out.append("<Relationships xmlns=\"$PACKAGE_RELATIONSHIPS\">")
            for ((target, id) in linkTargets) {
                out.append("<Relationship Id=\"rId").append(id).append("\" Type=\"$RELATIONSHIPS/hyperlink\" Target=\"")
                appendEscaped(out, uri(target))
                out.append("\" TargetMode=\"External\"/>")
            }
            out.append("</Relationships>")
            return out.toString()
        }

        private fun workbook(): String {
            val quoted = "'" + sheetName.replace("'", "''") + "'"
            val last = cellReference(rowCount, max(0, columns.size - 1)).let { ref ->
                "$" + ref.takeWhile { it.isLetter() } + "$" + ref.dropWhile { it.isLetter() }
            }
            return XML_HEADER +
                "<workbook xmlns=\"$MAIN\" xmlns:r=\"$RELATIONSHIPS\"><bookViews><workbookView/></bookViews><sheets>" +
                "<sheet name=\"" + escape(sheetName) + "\" sheetId=\"1\" r:id=\"rId1\"/></sheets>" +
                // The range of the autofilter, as Excel names it
                (if (columns.isNotEmpty()) "<definedNames><definedName name=\"_xlnm._FilterDatabase\" localSheetId=\"0\" hidden=\"1\">" +
                    escape("$quoted!\$A\$1:$last") + "</definedName></definedNames>" else "") +
                "</workbook>"
        }

        private fun contentTypes(): String = XML_HEADER +
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>" +
            "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>" +
            "<Override PartName=\"/xl/sharedStrings.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml\"/>" +
            "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>" +
            "<Override PartName=\"/docProps/app.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.extended-properties+xml\"/>" +
            "</Types>"
    }

    /** The characters of the address of a hyperlink, beyond which Excel removes it when it opens the workbook. */
    private const val MAX_LINK = 2079

    /** Whether [text] is a web address. */
    internal fun isLink(text: String): Boolean {
        if (text.length > 2000) return false
        val scheme = when {
            text.startsWith("https://", ignoreCase = true) -> 8
            text.startsWith("http://", ignoreCase = true) -> 7
            else -> return false
        }
        if (text.length <= scheme) return false
        return text.none { it.isWhitespace() }
    }

    /**
     * [link] as a URI: the characters a URI cannot hold as their UTF-8 bytes, percent-encoded (a surrogate pair as its
     * character), and a % that does not start an escape as %25.
     */
    internal fun uri(link: String): String {
        val out = StringBuilder(link.length)
        var i = 0
        while (i < link.length) {
            val c = link[i]
            val keep = c.code < 0x80 && (c.isLetterOrDigit() || c in URI_CHARACTERS) &&
                (c != '%' || (i + 2 < link.length && link[i + 1].isHexDigit() && link[i + 2].isHexDigit()))
            if (keep) {
                out.append(c)
                i++
                continue
            }
            val end = if (c.isHighSurrogate() && i + 1 < link.length && link[i + 1].isLowSurrogate()) i + 2 else i + 1
            for (b in link.substring(i, end).encodeToByteArray()) {
                out.append('%').append(HEX[(b.toInt() shr 4) and 0xF]).append(HEX[b.toInt() and 0xF])
            }
            i = end
        }
        return out.toString()
    }

    private const val URI_CHARACTERS = "-._~:/?#[]@!$&'()*+,;=%"
    private const val HEX = "0123456789ABCDEF"

    /** The number formats and the cell formats, registered as they are used. */
    private class Styles {
        private val formats = LinkedHashMap<String, Int>()
        private val xfs = LinkedHashMap<Long, Int>()

        init {
            xf(REGULAR, 0)
        }

        /** The id of the number format [code]. */
        fun format(code: String): Int =
            if (code.equals("General", ignoreCase = true)) 0 else formats.getOrPut(code) { 164 + formats.size }

        /** The index of the cell format of [font] and number format [format]. */
        fun xf(font: Int, format: Int): Int = xfs.getOrPut((font.toLong() shl 32) or format.toLong()) { xfs.size }

        fun xml(): String {
            val out = StringBuilder(XML_HEADER)
            out.append("<styleSheet xmlns=\"$MAIN\">")
            if (formats.isNotEmpty()) {
                out.append("<numFmts count=\"").append(formats.size).append("\">")
                for ((code, id) in formats) out.append("<numFmt numFmtId=\"").append(id).append("\" formatCode=\"").append(escape(code)).append("\"/>")
                out.append("</numFmts>")
            }
            out.append("<fonts count=\"3\"><font><sz val=\"11\"/><name val=\"Calibri\"/><family val=\"2\"/></font>")
            out.append("<font><b/><sz val=\"11\"/><name val=\"Calibri\"/><family val=\"2\"/></font>")
            out.append("<font><u/><sz val=\"11\"/><color rgb=\"FF0563C1\"/><name val=\"Calibri\"/><family val=\"2\"/></font></fonts>")
            out.append("<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>")
            out.append("<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>")
            out.append("<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>")
            out.append("<cellXfs count=\"").append(xfs.size).append("\">")
            for (key in xfs.keys) {
                val font = (key shr 32).toInt()
                val format = (key and 0xFFFFFFFFL).toInt()
                out.append("<xf numFmtId=\"").append(format).append("\" fontId=\"").append(font)
                    .append("\" fillId=\"0\" borderId=\"0\" xfId=\"0\"")
                if (format != 0) out.append(" applyNumberFormat=\"1\"")
                if (font != REGULAR) out.append(" applyFont=\"1\"")
                out.append("/>")
            }
            out.append("</cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>")
            out.append("</styleSheet>")
            return out.toString()
        }

        companion object {
            const val REGULAR = 0
            const val BOLD = 1
            const val LINK = 2
        }
    }

    /** XML written as UTF-8 by pieces, so that a large worksheet is never one string. */
    private class Utf8Builder {
        private val sink = ByteArraySink()
        private val text = StringBuilder(CHUNK + 1024)

        fun append(s: String): Utf8Builder {
            text.append(s)
            if (text.length >= CHUNK) flush()
            return this
        }

        fun append(c: Char): Utf8Builder {
            text.append(c)
            return this
        }

        fun appendText(s: String) {
            appendEscaped(text, s)
            if (text.length >= CHUNK) flush()
        }

        private fun flush() {
            val bytes = text.toString().encodeToByteArray()
            sink.write(bytes, 0, bytes.size)
            text.clear()
        }

        fun toByteArray(): ByteArray {
            flush()
            return sink.toByteArray()
        }

        companion object {
            const val CHUNK = 1 shl 16
        }
    }

    private const val ROOT_RELS = XML_HEADER +
        "<Relationships xmlns=\"$PACKAGE_RELATIONSHIPS\">" +
        "<Relationship Id=\"rId1\" Type=\"$RELATIONSHIPS/officeDocument\" Target=\"xl/workbook.xml\"/>" +
        "<Relationship Id=\"rId2\" Type=\"$RELATIONSHIPS/extended-properties\" Target=\"docProps/app.xml\"/>" +
        "</Relationships>"

    private const val WORKBOOK_RELS = XML_HEADER +
        "<Relationships xmlns=\"$PACKAGE_RELATIONSHIPS\">" +
        "<Relationship Id=\"rId1\" Type=\"$RELATIONSHIPS/worksheet\" Target=\"worksheets/sheet1.xml\"/>" +
        "<Relationship Id=\"rId2\" Type=\"$RELATIONSHIPS/styles\" Target=\"styles.xml\"/>" +
        "<Relationship Id=\"rId3\" Type=\"$RELATIONSHIPS/sharedStrings\" Target=\"sharedStrings.xml\"/>" +
        "</Relationships>"

    private const val APP = XML_HEADER +
        "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\">" +
        "<Application>MOLAP</Application></Properties>"
}
