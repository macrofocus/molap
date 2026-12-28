/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(InternalMolapApi::class)

package org.molap.excel

import org.molap.dataframe.InternalMolapApi
import org.molap.io.ByteArraySource
import org.molap.io.runNow
import org.molap.zip.ZipReader
import org.molap.xml.XmlReader
import org.molap.xml.XmlReader.Companion.END
import org.molap.xml.XmlReader.Companion.EOF
import org.molap.xml.XmlReader.Companion.START

/**
 * Reads the workbooks of Excel 2007 and later (.xlsx, .xlsm; Office Open XML, transitional or strict): a zip whose parts
 * are found through their relationships, the workbook (its worksheets and date system), the shared strings, the styles
 * (the number format of each cell style) and the worksheets, read with [XmlReader].
 *
 * @author Luc Girardin
 */
internal object XlsxReader {
    fun read(bytes: ByteArray): ExcelWorkbook {
        val zip = runNow { ZipReader.open(ByteArraySource(bytes)) }
        // The names of the parts ignore case
        val entries = zip.entries.filter { !it.isDirectory }.associateBy { it.name.removePrefix("/").lowercase() }
        val part: (String) -> ByteArray? = { path -> entries[path.lowercase()]?.let { runNow { zip.read(it) } } }

        val workbookPath = relationships(part, "")
            .firstOrNull { it.type.endsWith("/officeDocument") }?.target ?: "xl/workbook.xml"
        val workbookXml = part(workbookPath) ?: throw IllegalArgumentException("Not an Excel workbook: it has no $workbookPath")
        val workbookRelationships = relationships(part, workbookPath)

        val directory = workbookPath.substringBeforeLast('/', "")
        fun related(type: String, default: String): ByteArray? =
            part(workbookRelationships.firstOrNull { it.type.endsWith(type) }?.target ?: resolve(directory, default))
        val sharedStrings = related("/sharedStrings", "sharedStrings.xml")?.let { sharedStrings(it) } ?: emptyList()
        val formats = related("/styles", "styles.xml")?.let { styles(it) } ?: emptyList()

        var date1904 = false
        val sheets = ArrayList<ExcelSheet>()
        val reader = XmlReader(workbookXml)
        while (true) {
            when (reader.next()) {
                START -> when {
                    reader.isNamed("workbookPr") -> date1904 = reader.booleanAttribute("date1904")
                    reader.isNamed("sheet") -> {
                        val name = reader.attribute("name") ?: ""
                        val state = reader.attribute("state")
                        // r:id, the only attribute "id" of a sheet
                        val target = reader.attribute("id")?.let { id -> workbookRelationships.firstOrNull { it.id == id }?.target }
                        sheets.add(XlsxSheet(name, state == "hidden" || state == "veryHidden", { target?.let(part) }, sharedStrings, formats))
                    }
                }
                EOF -> break
            }
        }
        return ExcelWorkbook(sheets, date1904)
    }

    private class Relationship(val id: String, val type: String, val target: String)

    /** The relationships of the part [path] ("" for the package), their targets resolved to the names of the parts. */
    private fun relationships(part: (String) -> ByteArray?, path: String): List<Relationship> {
        val directory = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        val xml = part(if (directory.isEmpty()) "_rels/$name.rels" else "$directory/_rels/$name.rels") ?: return emptyList()
        val relationships = ArrayList<Relationship>()
        val reader = XmlReader(xml)
        while (true) {
            when (reader.next()) {
                START -> if (reader.isNamed("Relationship") && reader.attribute("TargetMode") != "External") {
                    val target = reader.attribute("Target") ?: continue
                    relationships.add(Relationship(reader.attribute("Id") ?: "", reader.attribute("Type") ?: "", resolve(directory, target)))
                }
                EOF -> break
            }
        }
        return relationships
    }

    /** The name of the part of [target], relative to [directory] unless it starts with a slash. */
    private fun resolve(directory: String, target: String): String {
        val segments = ArrayList<String>()
        if (!target.startsWith("/") && directory.isNotEmpty()) segments.addAll(directory.split('/'))
        for (segment in target.removePrefix("/").split('/')) {
            when (segment) {
                "", "." -> {}
                ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.size - 1)
                else -> segments.add(segment)
            }
        }
        return segments.joinToString("/")
    }

    /** The texts of the shared strings, the runs of rich text joined, without the phonetic guides of East Asian text. */
    private fun sharedStrings(xml: ByteArray): List<String> {
        val strings = ArrayList<String>()
        val reader = XmlReader(xml)
        while (true) {
            when (reader.next()) {
                START -> if (reader.isNamed("si")) strings.add(richText(reader))
                EOF -> break
            }
        }
        return strings
    }

    /** The text of the current rich text element (si, is): its t, also those of its runs, not those of its rPh. */
    private fun richText(reader: XmlReader): String {
        val parent = reader.depth - 1
        var text: String? = null
        var more: StringBuilder? = null
        while (true) {
            when (reader.next()) {
                START -> when {
                    reader.isNamed("t") -> {
                        val t = reader.readText()
                        when {
                            text == null -> text = t
                            more == null -> more = StringBuilder(text).append(t)
                            else -> more.append(t)
                        }
                    }
                    reader.isNamed("rPh") -> reader.skipElement()
                }
                END -> if (reader.depth == parent) break
                EOF -> break
            }
        }
        return decodeEscapes(more?.toString() ?: text ?: "")
    }

    /** The characters escaped as _xHHHH_ (_x000D_ for a carriage return), as POI decodes them. */
    private fun decodeEscapes(text: String): String {
        var at = text.indexOf("_x")
        if (at < 0) return text
        val out = StringBuilder(text.length)
        var copied = 0
        while (at >= 0) {
            val code = if (at + 7 <= text.length && text[at + 6] == '_') text.substring(at + 2, at + 6).takeIf { hex -> hex.all { it.isHexDigit() } }?.toInt(16) else null
            if (code != null) {
                out.append(text, copied, at).append(code.toChar())
                copied = at + 7
                at = text.indexOf("_x", copied)
            } else {
                at = text.indexOf("_x", at + 2)
            }
        }
        return out.append(text, copied, text.length).toString()
    }

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    /** The number format of each cell style (cellXfs), by the index of the style. */
    private fun styles(xml: ByteArray): List<ExcelNumberFormat> {
        val codes = HashMap<Int, String>()
        val styles = ArrayList<Int>()
        val reader = XmlReader(xml)
        var cellStyles = false
        while (true) {
            when (reader.next()) {
                START -> when {
                    reader.isNamed("numFmt") -> reader.attribute("formatCode")?.let { codes[reader.intAttribute("numFmtId", -1)] = it }
                    reader.isNamed("cellXfs") -> cellStyles = true
                    cellStyles && reader.isNamed("xf") -> styles.add(reader.intAttribute("numFmtId", 0))
                }
                END -> if (reader.isNamed("cellXfs")) cellStyles = false
                EOF -> break
            }
        }
        val formats = HashMap<Int, ExcelNumberFormat>()
        return styles.map { index -> formats.getOrPut(index) { ExcelNumberFormat.of(index, codes[index]) } }
    }

    private class XlsxSheet(
        name: String,
        hidden: Boolean,
        part: () -> ByteArray?,
        private val sharedStrings: List<String>,
        private val formats: List<ExcelNumberFormat>,
    ) : ExcelSheet(name, hidden) {
        // Inflated when first needed: the worksheets not chosen are only scanned
        private val xml: ByteArray? by lazy(part)
        private var scanned = false
        private var scannedSelected = false
        private var scannedSpan = 0

        override val selected: Boolean
            get() {
                scan()
                return scannedSelected
            }

        override val rowSpan: Int
            get() {
                scan()
                return scannedSpan
            }

        /** Reads whether the worksheet is selected and where its rows are, without reading its cells. */
        private fun scan() {
            if (scanned) return
            scanned = true
            val reader = XmlReader(xml ?: return)
            var first = -1
            var last = -1
            var previous = -1
            while (true) {
                when (reader.next()) {
                    START -> when {
                        reader.isNamed("sheetView") -> scannedSelected = reader.booleanAttribute("tabSelected")
                        reader.isNamed("row") -> {
                            val index = reader.intAttribute("r", previous + 2) - 1
                            if (first < 0 || index < first) first = index
                            if (index > last) last = index
                            previous = index
                        }
                        reader.isNamed("c") -> reader.skipElement()
                    }
                    END -> if (reader.isNamed("sheetData")) break
                    EOF -> break
                }
            }
            scannedSpan = if (first < 0) 0 else last - first
        }

        override fun rows(): List<ExcelRow> {
            val reader = XmlReader(xml ?: return emptyList())
            val rows = ArrayList<ExcelRow>()
            var previousRow = -1
            var cells: ArrayList<ExcelCell>? = null
            var rowIndex = 0
            var previousColumn = -1
            var sorted = true
            while (true) {
                when (reader.next()) {
                    START -> when {
                        reader.isNamed("row") -> {
                            rowIndex = reader.intAttribute("r", previousRow + 2) - 1
                            previousRow = rowIndex
                            cells = ArrayList()
                            previousColumn = -1
                        }
                        reader.isNamed("c") && cells != null -> {
                            val column = reader.columnAttribute("r").let { if (it < 0) previousColumn + 1 else it }
                            if (column <= previousColumn) sorted = false
                            previousColumn = column
                            cells.add(cell(reader, column))
                        }
                    }
                    END -> when {
                        reader.isNamed("row") && cells != null -> {
                            if (!sorted) {
                                cells = ArrayList(cells.sortedBy { it.column }.asReversed().distinctBy { it.column }.asReversed())
                                sorted = true
                            }
                            rows.add(ExcelRow(rowIndex, cells))
                            cells = null
                        }
                        reader.isNamed("sheetData") -> break
                    }
                    EOF -> break
                }
            }
            return if (rows.zipWithNext().all { (a, b) -> a.index < b.index }) rows else rows.sortedBy { it.index }.asReversed().distinctBy { it.index }.asReversed()
        }

        /** The cell of the current c element, read to its end. */
        private fun cell(reader: XmlReader, column: Int): ExcelCell {
            val format = formats.getOrNull(reader.intAttribute("s", 0)) ?: ExcelNumberFormat.GENERAL
            val type = reader.attribute("t")
            val parent = reader.depth - 1
            var value: String? = null
            var inline: String? = null
            var formula = false
            while (true) {
                when (reader.next()) {
                    START -> when {
                        reader.isNamed("v") -> value = reader.readText()
                        reader.isNamed("f") -> {
                            formula = true
                            reader.skipElement()
                        }
                        reader.isNamed("is") -> inline = richText(reader)
                        else -> reader.skipElement()
                    }
                    END -> if (reader.depth == parent) break
                    EOF -> break
                }
            }
            return when (type) {
                "s" -> ExcelCell(column, ExcelCell.STRING, 0.0, value?.trim()?.toIntOrNull()?.let { sharedStrings.getOrNull(it) } ?: "", format, formula)
                "inlineStr" -> ExcelCell(column, ExcelCell.STRING, 0.0, inline ?: value ?: "", format, formula)
                // The text result of a formula, or a date written as text (ISO 8601), as POI reads them
                "str", "d" -> ExcelCell(column, ExcelCell.STRING, 0.0, value ?: "", format, formula)
                "b" -> ExcelCell(column, ExcelCell.BOOLEAN, if (value?.trim() == "1" || value?.trim() == "true") 1.0 else 0.0, null, format, formula)
                "e" -> ExcelCell(column, ExcelCell.ERROR, 0.0, value ?: "", format, formula)
                else -> when {
                    value != null -> {
                        val number = if (value.isBlank()) 0.0 else value.trim().toDoubleOrNull()
                        if (number != null) {
                            ExcelCell(column, ExcelCell.NUMBER, number, null, format, formula)
                        } else {
                            ExcelCell(column, ExcelCell.STRING, 0.0, value, format, formula)
                        }
                    }
                    // A formula without a cached result is 0, as POI reads it
                    formula -> ExcelCell(column, ExcelCell.NUMBER, 0.0, null, format, true)
                    else -> ExcelCell(column, ExcelCell.BLANK, 0.0, null, format, false)
                }
            }
        }
    }
}
