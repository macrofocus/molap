/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.exporter

import org.molap.io.ByteArraySource
import org.molap.io.runNow
import org.molap.zip.ZipFormat
import org.molap.zip.ZipReader
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import org.molap.dataframe.dataFrameOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

class DataFrameXlsxTest {
    // halves of a surrogate pair, made at run time: as literals, the JS compiler writes them to its cache as "?"
    private val high = Char(0xD800)
    private val low = Char(0xDC00)

    private val frame = dataFrameOf("name", "price", "count", "ok", "day", "site")(
        "Alpha & <Co>", 1.5, 2, true, LocalDate(2024, 1, 15), "https://example.com/a?b=1&c=2",
        "  beta\u0001$high", null, 3, false, LocalDate(1900, 2, 28), "not a link",
        "Alpha & <Co>", Double.NaN, 4, null, null, "https://example.com/ä?q=ü",
    )

    private fun parts(bytes: ByteArray): Map<String, String> = runNow {
        val zip = ZipReader.open(ByteArraySource(bytes))
        zip.entries.associate { it.name to zip.read(it).decodeToString() }
    }

    @Test
    fun parts() {
        val bytes = DataFrameXlsx.write(frame, hyperlinks = { it == "site" })
        val parts = parts(bytes)
        assertEquals(
            setOf(
                "[Content_Types].xml", "_rels/.rels", "docProps/app.xml", "xl/workbook.xml", "xl/_rels/workbook.xml.rels",
                "xl/styles.xml", "xl/sharedStrings.xml", "xl/worksheets/sheet1.xml", "xl/worksheets/_rels/sheet1.xml.rels",
            ),
            parts.keys,
        )
        for ((name, xml) in parts) assertWellFormed(xml, name)
        // The sheet compressed
        val zip = runNow { ZipReader.open(ByteArraySource(bytes)) }
        assertEquals(ZipFormat.DEFLATED, zip["xl/worksheets/sheet1.xml"]!!.method)

        val sheet = parts.getValue("xl/worksheets/sheet1.xml")
        assertTrue("<pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>" in sheet)
        assertTrue("<autoFilter ref=\"A1:F4\"/>" in sheet)
        assertTrue("<dimension ref=\"A1:F4\"/>" in sheet)
        // Numbers, booleans, dates; NaN and null empty
        assertTrue("<c r=\"B2\"><v>1.5</v></c>" in sheet)
        assertTrue("<c r=\"C4\"><v>4</v></c>" in sheet)
        assertFalse("r=\"B3\"" in sheet)
        assertFalse("r=\"B4\"" in sheet)
        assertTrue("<c r=\"D2\" t=\"b\"><v>1</v></c>" in sheet)
        assertTrue("<c r=\"D3\" t=\"b\"><v>0</v></c>" in sheet)
        assertTrue(Regex("<c r=\"E2\" s=\"\\d+\"><v>45306</v></c>").containsMatchIn(sheet), sheet)
        // 28 February 1900: Excel's day 59, before its 29 February
        assertTrue(Regex("<c r=\"E3\" s=\"\\d+\"><v>59</v></c>").containsMatchIn(sheet))
        // The hyperlinks, the same text written once in the shared strings
        assertTrue("<hyperlink ref=\"F2\" r:id=\"rId1\"/>" in sheet)
        assertTrue("<hyperlink ref=\"F4\" r:id=\"rId2\"/>" in sheet)
        assertFalse("ref=\"F3\"" in sheet)
        val rels = parts.getValue("xl/worksheets/_rels/sheet1.xml.rels")
        assertTrue("Target=\"https://example.com/a?b=1&amp;c=2\" TargetMode=\"External\"" in rels)
        assertTrue("Target=\"https://example.com/%C3%A4?q=%C3%BC\"" in rels)
        val strings = parts.getValue("xl/sharedStrings.xml")
        assertTrue("count=\"12\" uniqueCount=\"11\"" in strings, strings)
        assertTrue("<si><t>Alpha &amp; &lt;Co&gt;</t></si>" in strings)
        // The invalid characters removed, the spaces kept
        assertTrue("<si><t xml:space=\"preserve\">  beta</t></si>" in strings)
        // The header bold, the date format
        val styles = parts.getValue("xl/styles.xml")
        assertTrue("formatCode=\"yyyy-mm-dd\"" in styles)
        assertTrue("<font><b/>" in styles)
        val workbook = parts.getValue("xl/workbook.xml")
        assertTrue("<sheet name=\"Data\"" in workbook)
        assertTrue("'Data'!\$A\$1:\$F\$4" in workbook)
    }

    @Test
    fun columnsRowsLabelsAndFormats() {
        val bytes = DataFrameXlsx.write(
            frame,
            columns = listOf("count", "name"),
            rows = listOf(2, 0),
            labels = { if (it == "count") "How many" else null },
            formats = { if (it == "count") "#,##0.00" else null },
            sheetName = "Prices: 2024/25",
            compressionLevel = 0,
        )
        val parts = parts(bytes)
        for ((name, xml) in parts) assertWellFormed(xml, name)
        val sheet = parts.getValue("xl/worksheets/sheet1.xml")
        assertTrue("<dimension ref=\"A1:B3\"/>" in sheet)
        assertTrue(Regex("<c r=\"A2\" s=\"\\d+\"><v>4</v></c>").containsMatchIn(sheet))
        assertTrue(Regex("<c r=\"A3\" s=\"\\d+\"><v>2</v></c>").containsMatchIn(sheet))
        assertFalse("hyperlink" in sheet)
        assertFalse("xl/worksheets/_rels/sheet1.xml.rels" in parts)
        assertTrue("<si><t>How many</t></si>" in parts.getValue("xl/sharedStrings.xml"))
        assertTrue("formatCode=\"#,##0.00\"" in parts.getValue("xl/styles.xml"))
        assertTrue("<sheet name=\"Prices  2024 25\"" in parts.getValue("xl/workbook.xml"))
    }

    @Test
    fun datesAndTimes() {
        val df = dataFrameOf("at", "local", "time")(
            Instant.parse("2024-01-15T12:00:00Z"), LocalDateTime(2024, 1, 15, 6, 0), LocalTime(18, 0),
            null, LocalDateTime(1899, 12, 31, 0, 0), null,
        )
        val sheet = parts(DataFrameXlsx.write(df)).getValue("xl/worksheets/sheet1.xml")
        assertTrue(Regex("<c r=\"A2\" s=\"\\d+\"><v>45306.5</v></c>").containsMatchIn(sheet), sheet)
        assertTrue(Regex("<c r=\"B2\" s=\"\\d+\"><v>45306.25</v></c>").containsMatchIn(sheet))
        assertTrue(Regex("<c r=\"C2\" s=\"\\d+\"><v>0.75</v></c>").containsMatchIn(sheet))
        // Before 1900: its text
        assertTrue("<c r=\"B3\" t=\"s\">" in sheet)
    }

    @Test
    fun formatCodes() {
        assertEquals("#,##0.00", DataFrameXlsx.formatCode("#,##0.00"))
        assertEquals("0.0%", DataFrameXlsx.formatCode("0.0%"))
        assertEquals("\$#,##0", DataFrameXlsx.formatCode("'$'#,##0"))
        assertEquals("\"CHF\" #,##0.-", DataFrameXlsx.formatCode("'CHF' #,##0.-"))
        assertEquals("#,##0 \"CHF\"", DataFrameXlsx.formatCode("#,##0 CHF"))
        assertEquals("#,##0.00;(#,##0.00)", DataFrameXlsx.formatCode("#,##0.00;(#,##0.00)"))
        assertEquals("0.##E+0", DataFrameXlsx.formatCode("0.##E0"))
        assertEquals("0\"%\"", DataFrameXlsx.formatCode("0'%'"))
        assertEquals("0' \"h\"", DataFrameXlsx.formatCode("0'' h"))
        assertEquals("0\\\"", DataFrameXlsx.formatCode("0\""))
        assertEquals("0.0 \"days\"", DataFrameXlsx.formatCode("0.0 'days'"))
    }

    @Test
    fun helpers() {
        assertEquals("A1", DataFrameXlsx.cellReference(0, 0))
        assertEquals("AA10", DataFrameXlsx.cellReference(9, 26))
        assertEquals("XFD", DataFrameXlsx.columnName(16_383))
        assertEquals("1.5", DataFrameXlsx.number(1.5))
        assertEquals("-3", DataFrameXlsx.number(-3.0))
        assertEquals("Sheet1", DataFrameXlsx.sheetName("[]"))
        assertEquals(31, DataFrameXlsx.sheetName("x".repeat(40)).length)
        assertEquals("a &amp; b&quot;\t😀", DataFrameXlsx.escape("a & b\"\u0000\t$low😀\uFFFF"))
        assertTrue(DataFrameXlsx.isLink("HTTPS://example.com"))
        assertFalse(DataFrameXlsx.isLink("https://"))
        assertFalse(DataFrameXlsx.isLink("ftp://example.com"))
        assertFalse(DataFrameXlsx.isLink("https://example.com/a b"))
    }

    @Test
    fun excelEscapesLinksAndLimits() {
        val df = dataFrameOf("text", "link", "day")(
            "a\r\nb", "https://example.com/\uD83D\uDE00?p=100%&q=%20", LocalDate(10000, 1, 1),
            "_x0041_ and _x12_", "https://example.com/" + "ü".repeat(1000), LocalDate(9999, 12, 31),
        )
        val parts = parts(DataFrameXlsx.write(df, hyperlinks = { it == "link" }))
        for ((name, xml) in parts) assertWellFormed(xml, name)
        val strings = parts.getValue("xl/sharedStrings.xml")
        // A carriage return as Excel writes it (XML would read it as a line feed), a text looking like an escape kept
        assertTrue("<si><t>a_x000D_\nb</t></si>" in strings, strings)
        assertTrue("<si><t>_x005F_x0041_ and _x12_</t></si>" in strings, strings)
        // The emoji as its four bytes, a lone % escaped, an escape kept; the address too long for Excel left as text
        val rels = parts.getValue("xl/worksheets/_rels/sheet1.xml.rels")
        assertTrue("Target=\"https://example.com/%F0%9F%98%80?p=100%25&amp;q=%20\"" in rels, rels)
        val sheet = parts.getValue("xl/worksheets/sheet1.xml")
        assertTrue("<hyperlink ref=\"B2\"" in sheet)
        assertFalse("<hyperlink ref=\"B3\"" in sheet)
        // After Excel's last day: the text of the date
        assertTrue("<c r=\"C2\" t=\"s\">" in sheet)
        assertTrue(Regex("<c r=\"C3\" s=\"\\d+\"><v>2958465</v></c>").containsMatchIn(sheet), sheet)
        // Sheet names: an apostrophe left at the end by the cut removed, a surrogate pair not cut
        assertEquals("x".repeat(30), DataFrameXlsx.sheetName("x".repeat(30) + "'yz"))
        assertEquals("x".repeat(30), DataFrameXlsx.sheetName("x".repeat(30) + "\uD83D\uDE00"))
        assertEquals("Sheet1", DataFrameXlsx.sheetName("''"))
    }

    @Test
    fun emptyAndTooLarge() {
        val empty = dataFrameOf("a")("x").let { DataFrameXlsx.write(it, rows = emptyList()) }
        val sheet = parts(empty).getValue("xl/worksheets/sheet1.xml")
        assertTrue("<autoFilter ref=\"A1:A1\"/>" in sheet)
        assertWellFormed(sheet, "sheet")
        assertFailsWith<IllegalArgumentException> {
            DataFrameXlsx.write(frame, rows = object : Iterable<Int> {
                override fun iterator() = (0 until DataFrameXlsx.MAX_ROWS + 1).map { it % 3 }.iterator()
            })
        }
    }

    companion object {
        /** Checks that [xml] is well formed: its elements nested, its attributes quoted, its references known. */
        fun assertWellFormed(xml: String, name: String) {
            val stack = ArrayList<String>()
            var i = 0
            var roots = 0
            fun fail(message: String): Nothing = throw AssertionError("$name at $i: $message")
            fun checkText(from: Int, to: Int) {
                var j = from
                while (j < to) {
                    val c = xml[j]
                    if (c == '<') fail("< in text")
                    if (c == '&') {
                        val end = xml.indexOf(';', j)
                        if (end < 0 || end > to) fail("unterminated reference")
                        val ref = xml.substring(j + 1, end)
                        if (ref !in setOf("amp", "lt", "gt", "quot", "apos") && !Regex("#[0-9]+|#x[0-9a-fA-F]+").matches(ref)) fail("reference $ref")
                        j = end
                    }
                    if (c < ' ' && c != '\t' && c != '\n' && c != '\r') fail("control character ${c.code}")
                    if (c.isSurrogate()) {
                        if (!(c.isHighSurrogate() && j + 1 < to && xml[j + 1].isLowSurrogate())) fail("lone surrogate")
                        j++
                    }
                    j++
                }
            }
            if (xml.startsWith("<?xml")) i = xml.indexOf("?>") + 2
            while (i < xml.length) {
                val lt = xml.indexOf('<', i)
                if (lt < 0) {
                    if (xml.substring(i).isNotBlank()) fail("text after the root")
                    break
                }
                if (stack.isEmpty() && xml.substring(i, lt).isNotBlank()) fail("text outside the root")
                checkText(i, lt)
                val gt = xml.indexOf('>', lt)
                if (gt < 0) fail("unterminated tag")
                val tag = xml.substring(lt + 1, gt)
                when {
                    tag.startsWith("/") -> {
                        val open = stack.removeLastOrNull() ?: fail("closing ${tag.substring(1)} without opening")
                        if (open != tag.substring(1).trim()) fail("closing ${tag.substring(1)} in $open")
                    }
                    else -> {
                        val selfClosing = tag.endsWith("/")
                        val body = if (selfClosing) tag.dropLast(1) else tag
                        val elementName = body.takeWhile { !it.isWhitespace() }
                        if (elementName.isEmpty() || !Regex("[A-Za-z_][\\w.:-]*").matches(elementName)) fail("element name '$elementName'")
                        val attributes = body.substring(elementName.length)
                        val attribute = Regex("\\s+([A-Za-z_][\\w.:-]*)=\"([^\"<]*)\"")
                        var at = 0
                        val seen = HashSet<String>()
                        while (at < attributes.length) {
                            val m = attribute.matchAt(attributes, at)
                            if (m == null) {
                                if (attributes.substring(at).isBlank()) break
                                fail("attributes '${attributes.substring(at)}'")
                            }
                            if (!seen.add(m.groupValues[1])) fail("attribute ${m.groupValues[1]} twice")
                            // The value ends before the closing quote, the last character of the match
                            val valueEnd = lt + 1 + elementName.length + m.range.last
                            checkText(valueEnd - m.groupValues[2].length, valueEnd)
                            at = m.range.last + 1
                        }
                        if (stack.isEmpty()) roots++
                        if (!selfClosing) stack.add(elementName)
                    }
                }
                i = gt + 1
            }
            if (stack.isNotEmpty()) fail("unclosed ${stack.last()}")
            if (roots != 1) fail("$roots roots")
        }
    }
}
