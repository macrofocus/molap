/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import org.molap.dataframe.DataFrame

/**
 * Reads a table of an HTML document or fragment (a page, or the HTML a browser or Excel copies to the clipboard), as
 * HTMLTableDataSource of the Java applications: of its tables, the one with the most cells; the names of the columns
 * from its first row with header cells (`<th>`), else from its first row; the other rows with data cells (`<td>`) as
 * its rows. The text of a cell with its white space collapsed and its footnote markers ("[1]", "[a]") left out; the
 * numbers written with thousands separators ("1,234") or as percentages ("12.5%", a number of percents) read as
 * numbers, the types of the columns inferred then as in delimited text ([readCsv]). A cell spanning columns
 * (`colspan`) is followed by empty ones, so that the next stay in their columns.
 *
 * @throws IllegalArgumentException when [html] has no table
 */
fun DataFrame.Companion.readHtmlTable(html: String): DataFrame<Int, String, Any?> {
    val table = HtmlTables.parse(html).maxByOrNull { rows -> rows.sumOf { it.size } }?.takeIf { rows -> rows.any { it.isNotEmpty() } }
        ?: throw IllegalArgumentException("No table in the HTML")
    val headerIndex = table.indexOfFirst { row -> row.any { it.header } }.takeIf { it >= 0 } ?: table.indexOfFirst { it.isNotEmpty() }
    val header = table[headerIndex]
    val rows = table.filterIndexed { i, row -> i != headerIndex && row.any { !it.header } }
    val width = maxOf(header.size, rows.maxOfOrNull { it.size } ?: 0)
    val text = StringBuilder()
    fun field(value: String) {
        // Quoted, but empty for none: null
        if (value.isNotEmpty()) text.append('"').append(value.replace("\"", "\"\"")).append('"')
    }
    val unique = HashSet<String>()
    for (c in 0 until width) {
        if (c > 0) text.append(',')
        var name = header.getOrNull(c)?.text?.takeIf { it.isNotEmpty() } ?: "Column ${c + 1}"
        while (!unique.add(name)) name = "$name-0"
        field(name)
    }
    text.append('\n')
    for (row in rows) {
        for (c in 0 until width) {
            if (c > 0) text.append(',')
            field(HtmlTables.value(row.getOrNull(c)?.text ?: ""))
        }
        text.append('\n')
    }
    return DataFrame.readCsv(text.toString(), ',')
}

/** Whether [html] has a table ([readHtmlTable]). */
fun hasHtmlTable(html: String): Boolean = HtmlTables.parse(html).any { rows -> rows.any { it.isNotEmpty() } }

/**
 * Finds the tables of an HTML text, their rows and cells, and reads the numbers of the cells, for [readHtmlTable].
 *
 * @author Luc Girardin
 */
internal object HtmlTables {
    /**
     * A cell of a table: whether it is a [header] (`th`), its [content] as it is collected, and its [text] once
     * cleaned.
     */
    class Cell(val header: Boolean) {
        val content = StringBuilder()
        var text: String = ""
    }

    /** The tables of [html] (nested ones too), each as its rows of cells, their texts cleaned. */
    fun parse(html: String): List<List<List<Cell>>> {
        val tables = ArrayList<List<List<Cell>>>()
        val open = ArrayList<ArrayList<ArrayList<Cell>>>()
        var cell: Cell? = null
        val cells = ArrayList<Cell>()
        fun closeCell() {
            cell = null
        }
        var i = 0
        val n = html.length
        while (i < n) {
            val c = html[i]
            if (c != '<') {
                val end = html.indexOf('<', i).let { if (it < 0) n else it }
                cell?.content?.append(decodeEntities(html, i, end))
                i = end
                continue
            }
            if (html.startsWith("<!--", i)) {
                i = html.indexOf("-->", i + 4).let { if (it < 0) n else it + 3 }
                continue
            }
            if (i + 1 < n && (html[i + 1] == '!' || html[i + 1] == '?')) {
                i = html.indexOf('>', i).let { if (it < 0) n else it + 1 }
                continue
            }
            val closing = i + 1 < n && html[i + 1] == '/'
            var j = if (closing) i + 2 else i + 1
            val nameStart = j
            while (j < n && (html[j].isLetterOrDigit() || html[j] == ':' || html[j] == '-')) j++
            if (j == nameStart) {
                // Not a tag: a "<" of the text
                cell?.content?.append('<')
                i++
                continue
            }
            val name = html.substring(nameStart, j).lowercase()
            // The end of the tag, past the quoted values of its attributes
            var quote = 0.toChar()
            val attributesStart = j
            while (j < n) {
                val ch = html[j]
                if (quote != 0.toChar()) {
                    if (ch == quote) quote = 0.toChar()
                } else if (ch == '"' || ch == '\'') {
                    quote = ch
                } else if (ch == '>') {
                    break
                }
                j++
            }
            val attributes = html.substring(attributesStart, minOf(j, n))
            i = minOf(j + 1, n)
            if (!closing && (name == "script" || name == "style")) {
                // Their text is not text of the page
                val end = html.indexOf("</$name", i, ignoreCase = true)
                i = if (end < 0) n else html.indexOf('>', end).let { if (it < 0) n else it + 1 }
                continue
            }
            when (name) {
                "table" -> if (closing) {
                    closeCell()
                    if (open.isNotEmpty()) tables.add(open.removeAt(open.size - 1))
                } else {
                    closeCell()
                    open.add(ArrayList())
                }
                "tr" -> if (!closing && open.isNotEmpty()) {
                    closeCell()
                    open.last().add(ArrayList())
                } else if (closing) {
                    closeCell()
                }
                "td", "th" -> if (!closing && open.isNotEmpty()) {
                    val table = open.last()
                    if (table.isEmpty()) table.add(ArrayList())
                    val created = Cell(name == "th")
                    table.last().add(created)
                    cells.add(created)
                    cell = created
                    // A cell over several columns, followed by empty ones
                    val span = SPAN.find(attributes)?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 1000) ?: 1
                    for (k in 1 until span) table.last().add(Cell(name == "th").also { cells.add(it) })
                } else if (closing) {
                    closeCell()
                }
                "br", "p", "div", "li" -> cell?.content?.append(' ')
            }
        }
        while (open.isNotEmpty()) tables.add(open.removeAt(open.size - 1))
        for (created in cells) {
            created.text = created.content.toString().replace(' ', ' ').replace(FOOTNOTE, "").replace(SPACE, " ").trim()
        }
        return tables
    }

    private val SPAN = Regex("""colspan\s*=\s*["']?\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val FOOTNOTE = Regex("""\[[^\[\]]{1,12}\]""")
    private val SPACE = Regex("""\s+""")
    private val GROUPED = Regex("""[-+−]?\d{1,3}(,\d{3})+(\.\d+)?""")
    private val PERCENT = Regex("""[-+−]?(\d+(\.\d*)?|\.\d+)\s*%""")

    /** The text of a cell, a number written with thousands separators or as a percentage as a plain number. */
    fun value(text: String): String = when {
        GROUPED.matches(text) -> text.replace(",", "").replace('−', '-').removePrefix("+")
        PERCENT.matches(text) -> text.removeSuffix("%").trim().replace('−', '-').removePrefix("+")
        text.length > 1 && text[0] == '−' && text.substring(1).toDoubleOrNull() != null -> "-" + text.substring(1)
        else -> text
    }

    private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "minus" to "−", "ndash" to "–", "mdash" to "—")

    /** The text of [html] from [start] until [end] with its character references replaced. */
    fun decodeEntities(html: String, start: Int, end: Int): String {
        val amp = html.indexOf('&', start)
        if (amp < 0 || amp >= end) return html.substring(start, end)
        val out = StringBuilder()
        var i = start
        while (i < end) {
            val ch = html[i]
            if (ch == '&') {
                val semicolon = html.indexOf(';', i)
                if (semicolon in (i + 2)..minOf(end - 1, i + 10)) {
                    val entity = html.substring(i + 1, semicolon)
                    val decoded = when {
                        entity.startsWith("#x") || entity.startsWith("#X") -> entity.substring(2).toIntOrNull(16)?.let(::codePoint)
                        entity.startsWith("#") -> entity.substring(1).toIntOrNull()?.let(::codePoint)
                        else -> NAMED[entity]
                    }
                    if (decoded != null) {
                        out.append(decoded)
                        i = semicolon + 1
                        continue
                    }
                }
            }
            out.append(ch)
            i++
        }
        return out.toString()
    }

    private fun codePoint(code: Int): String? = when {
        code in 0..0xFFFF -> code.toChar().toString()
        code in 0x10000..0x10FFFF -> {
            val v = code - 0x10000
            charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
        }
        else -> null
    }
}
