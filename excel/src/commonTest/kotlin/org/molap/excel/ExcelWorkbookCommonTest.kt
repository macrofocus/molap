/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.excel

import org.molap.compression.Inflate
import org.molap.io.ByteArraySink
import org.molap.zip.ZipWriter
import org.molap.dataframe.DataFrame
import kotlin.io.encoding.Base64
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** The workbooks read in common code, on every platform (on the JVM, ExcelWorkbookTest compares them with POI). */
@OptIn(ExperimentalTime::class)
class ExcelWorkbookCommonTest {
    private fun DataFrame<Int, String, Any?>.column(name: String): List<Any?> = (0 until rowCount).map { getValueAt(it, name) }

    private fun assertColumn(frame: DataFrame<Int, String, Any?>, name: String, type: KClass<*>, vararg values: Any?) {
        assertEquals(type, frame.getColumnClass(name), "The class of $name")
        assertEquals(values.toList(), frame.column(name), name)
    }

    /**
     * A workbook of Excel 97-2004 written by POI: the worksheets Notes, Data (selected, the column names in its second
     * row) and Hidden; numbers, dates, booleans, text, formulas of numbers and of text.
     */
    @Test
    fun xls() {
        val bytes = Inflate.gunzip(Base64.decode(XLS))
        val workbook = ExcelWorkbook.read(bytes)
        assertEquals(listOf("Notes", "Data", "Hidden"), workbook.sheets.map { it.name })
        assertEquals(listOf("Notes", "Data"), workbook.visibleSheets().map { it.name })
        assertEquals("Data", workbook.sheets.single { it.selected }.name)

        val frame = readExcelWorkbook(bytes, null, null, null)
        assertEquals(listOf("Name", "Value", "Count", "Date", "Flag", "Label", "Mixed", "2026"), frame.columns().toList())
        assertColumn(frame, "Name", String::class, "Zürich", "Genève", "Bern")
        assertColumn(frame, "Value", Double::class, 1.5, -2.25, 1e6)
        // The formula C4*2 of the second row
        assertColumn(frame, "Count", Int::class, 2, 4, 4)
        assertColumn(frame, "Date", Instant::class, Instant.parse("2023-03-15T00:00:00Z"), Instant.parse("2023-03-16T12:00:00Z"), Instant.parse("2023-04-15T00:00:00Z"))
        assertColumn(frame, "Flag", Boolean::class, true, false, true)
        assertColumn(frame, "Label", String::class, "Formula Zürich", "B", "A")
        // Numbers and text: text, the numbers as Excel shows them
        assertColumn(frame, "Mixed", String::class, "1", "n/a", "0.5")
        // A column without values (those of the column before have no name)
        assertColumn(frame, "2026", String::class, null, null, null)

        val notes = readExcelWorkbook(bytes, "notes", null, null)
        assertEquals(listOf("Some notes"), notes.columns().toList())
        assertEquals(listOf(listOf("Some notes"), emptyList(), emptyList(), listOf(null, "about the data")), workbook.rows(workbook.sheet("Notes")!!))
        val chosen = workbook.selectSheet(null) { names, selected ->
            assertEquals(listOf("Notes", "Data"), names)
            selected
        }
        assertEquals("Data", chosen?.name)
    }

    /**
     * A workbook of Excel 2007 and later, as different writers write them: shared and inline strings, rich text with a
     * phonetic guide, escaped characters, styles of dates and percentages, prefixed elements (x:row), rows and cells
     * without their reference, a hidden worksheet and one of a single row.
     */
    @Test
    fun xlsx() {
        val bytes = xlsx(
            "_rels/.rels" to relationships("rId1" to ("officeDocument" to "xl/workbook.xml")),
            "xl/workbook.xml" to """
                <workbook xmlns="$MAIN" xmlns:r="$RELATIONSHIPS"><workbookPr/><sheets>
                <sheet name="Summary" sheetId="1" r:id="rId1"/><sheet name="Data" sheetId="2" r:id="rId2"/>
                <sheet name="Hidden" sheetId="3" state="hidden" r:id="rId3"/><sheet name="One row" sheetId="4" r:id="rId4"/>
                </sheets></workbook>
            """,
            "xl/_rels/workbook.xml.rels" to relationships(
                "rId1" to ("worksheet" to "worksheets/sheet1.xml"),
                "rId2" to ("worksheet" to "/xl/worksheets/sheet2.xml"),
                "rId3" to ("worksheet" to "worksheets/sheet3.xml"),
                "rId4" to ("worksheet" to "worksheets/sheet4.xml"),
                "rId5" to ("sharedStrings" to "sharedStrings.xml"),
                "rId6" to ("styles" to "styles.xml"),
            ),
            "xl/styles.xml" to """
                <styleSheet xmlns="$MAIN"><numFmts count="1"><numFmt numFmtId="164" formatCode="0.0%"/></numFmts>
                <cellStyleXfs count="1"><xf numFmtId="14"/></cellStyleXfs>
                <cellXfs count="4"><xf numFmtId="0" xfId="0"/><xf numFmtId="14" xfId="0" applyNumberFormat="1"/>
                <xf numFmtId="164" xfId="0"/><xf numFmtId="22" xfId="0"/></cellXfs></styleSheet>
            """,
            "xl/sharedStrings.xml" to """
                <sst xmlns="$MAIN" count="7" uniqueCount="7"><si><t>Name</t></si><si><t>Value</t></si>
                <si><r><rPr><b/></rPr><t>Da</t></r><r><t>te</t></r><rPh sb="0" eb="1"><t>デート</t></rPh></si>
                <si><t>Zürich &amp; co</t></si><si><t>line_x000D_break</t></si><si><t>Flag</t></si><si><t xml:space="preserve"> Share </t></si></sst>
            """,
            "xl/worksheets/sheet1.xml" to """
                <worksheet xmlns="$MAIN"><sheetViews><sheetView workbookViewId="0"/></sheetViews><sheetData>
                <row r="1"><c r="A1" t="inlineStr"><is><t>Total</t></is></c></row>
                <row r="3"><c r="B3"><v>42</v></c></row></sheetData></worksheet>
            """,
            "xl/worksheets/sheet2.xml" to """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <x:worksheet xmlns:x="$MAIN"><x:sheetViews><x:sheetView tabSelected="1" workbookViewId="0"/></x:sheetViews><x:sheetData>
                <x:row r="2"><x:c r="A2" t="s"><x:v>0</x:v></x:c><x:c r="B2" t="s"><x:v>1</x:v></x:c><x:c r="C2" t="s"><x:v>2</x:v></x:c>
                <x:c r="D2" t="s"><x:v>5</x:v></x:c><x:c r="E2" t="s"><x:v>6</x:v></x:c><x:c r="F2" t="inlineStr"><x:is><x:t>Comment</x:t></x:is></x:c></x:row>
                <x:row r="3"><x:c r="A3" t="s"><x:v>3</x:v></x:c><x:c r="B3"><x:v>1.5</x:v></x:c><x:c r="C3" s="1"><x:v>45000</x:v></x:c>
                <x:c r="D3" t="b"><x:v>1</x:v></x:c><x:c r="E3" s="2"><x:v>0.25</x:v></x:c><x:c r="F3" t="str"><x:f>A3</x:f><x:v>  computed  </x:v></x:c></x:row>
                <x:row><x:c t="s"><x:v>4</x:v></x:c><x:c><x:v>-2</x:v></x:c><x:c s="3"><x:v>45001.75</x:v></x:c><x:c t="b"><x:v>0</x:v></x:c>
                <x:c t="e"><x:v>#N/A</x:v></x:c><x:c s="0"/></x:row>
                <x:row r="5"/>
                <!-- a comment -->
                <x:row r="6"><x:c r="A6" t="inlineStr"><x:is><x:r><x:t xml:space="preserve">Rich </x:t></x:r><x:r><x:t>text</x:t></x:r></x:is></x:c>
                <x:c r="B6"><x:v>3</x:v></x:c><x:c r="E6" s="2"><x:v>1</x:v></x:c><x:c r="F6"><x:v>7</x:v></x:c></x:row>
                </x:sheetData></x:worksheet>
            """.trimIndent(),
            "xl/worksheets/sheet3.xml" to """
                <worksheet xmlns="$MAIN"><sheetData><row r="1"><c r="A1"><v>1</v></c></row><row r="2"><c r="A2"><v>2</v></c></row></sheetData></worksheet>
            """,
            "xl/worksheets/sheet4.xml" to """
                <worksheet xmlns="$MAIN"><sheetData><row r="1"><c r="A1"><v>1</v></c></row></sheetData></worksheet>
            """,
        )
        val workbook = ExcelWorkbook.read(bytes)
        assertEquals(listOf("Summary", "Data"), workbook.visibleSheets().map { it.name })

        val frame = readExcelWorkbook(bytes, null, null, null)
        assertEquals(listOf("Name", "Value", "Date", "Flag", "Share", "Comment"), frame.columns().toList())
        assertColumn(frame, "Name", String::class, "Zürich & co", "line\rbreak", "Rich text")
        assertColumn(frame, "Value", Double::class, 1.5, -2.0, 3.0)
        assertColumn(frame, "Date", Instant::class, Instant.parse("2023-03-15T00:00:00Z"), Instant.parse("2023-03-16T18:00:00Z"), null)
        assertColumn(frame, "Flag", Boolean::class, true, false, null)
        // An error is no value
        assertColumn(frame, "Share", Double::class, 0.25, null, 1.0)
        assertColumn(frame, "Comment", String::class, "computed", null, "7")

        assertEquals(listOf(listOf("Total"), emptyList(), listOf(null, 42.0)), workbook.rows(workbook.selectSheet("SUMMARY", null)!!))
        assertEquals(listOf("Total"), readExcelWorkbook(bytes, "Summary", null, null).columns().toList())
    }

    @Test
    fun notAWorkbook() {
        assertFailsWith<IllegalArgumentException> { ExcelWorkbook.read("Name,Value\na,1\n".encodeToByteArray()) }
    }

    /** The numbers shown as Excel shows them, which relies on the shortest representation of doubles on each platform. */
    @Test
    fun numberFormats() {
        val general = ExcelNumberFormat.GENERAL
        assertEquals(
            listOf("0", "0.5", "-1234.5678", "0.3333333333", "12345678902", "1.23457E+11", "1E-10", "0.000123456", "2026"),
            listOf(0.0, 0.5, -1234.5678, 1.0 / 3, 12345678901.5, 123456789012.0, 1e-10, 0.000123456, 2026.0).map { general.format(it, false) },
        )
        assertEquals("1,234.57", ExcelNumberFormat.of(4, null).format(1234.5678, false))
        assertEquals("(1,234.57)", ExcelNumberFormat.of(39, null).format(-1234.5678, false))
        assertEquals("12.5%", ExcelNumberFormat.of(164, "0.0%").format(0.125, false))
        assertEquals("1.23E+03", ExcelNumberFormat.of(11, null).format(1234.5678, false))
        assertEquals("3/15/23", ExcelNumberFormat.of(14, null).format(45000.0, false))
        assertEquals("Thursday, March 16, 2023 18:00", ExcelNumberFormat.of(164, "dddd, mmmm d, yyyy hh:mm").format(45001.75, false))
        assertEquals("2 1/2", ExcelNumberFormat.of(12, null).format(2.5, false))
    }

    private fun relationships(vararg relationships: Pair<String, Pair<String, String>>): String =
        "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            relationships.joinToString("") { (id, typeAndTarget) ->
                "<Relationship Id=\"$id\" Type=\"$RELATIONSHIPS/${typeAndTarget.first}\" Target=\"${typeAndTarget.second}\"/>"
            } + "</Relationships>"

    private fun xlsx(vararg parts: Pair<String, String>): ByteArray {
        val sink = ByteArraySink()
        val zip = ZipWriter(sink)
        for ((name, xml) in parts) zip.add(name, xml.trim().encodeToByteArray())
        zip.finish()
        return sink.toByteArray()
    }

    companion object {
        private const val MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        private const val RELATIONSHIPS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

        /** The workbook of [xls], written by Apache POI 6.0.0, gzipped. */
        private val XLS = """
            H4sIAAAAAAACA+1YXWgcVRQ+9+7M7G5+9ieNRlObjpvE5j8pKBRrs5saqw+2SMUqWomb7GBCN7uy3ah9EFdt3ioKvgpa8EFf/AHRB0WSNx8Kij4U+pQK
            guCLgkKFtON3z52ZnV0bTWhRqznLN3fOuefec+7PuffMfv1Veu3sR90XqYn2U4SuuHGyQjIRVkgRSU92xXVdv97dphuKjlIZvyrZdB+VUFboFG2FbiZT
            +H2JTbaJALU2/f4orFfoBM2yHydoq9RBUoTHs9l28220TV7sXgZUaYA3ARXzUSAGxD2dbfpvkopZ6cXkRuvfArQCKmTagQSQ1FcApTkGiXYAncBNfCYQ
            dQG3ALcC3cBO4DZgF9AD7AZs4HYgA/QCfUA/cAewBxgABoEhYBgYAUaBMWAcmAD2bu/Pa6J4DKtomfRt6lx0ylv7i9gRHxqrvC++A47TM2p/FJfm7L+N
            DrIPeaF8OCAszi4kvQkksKekPvl536nnB6z3udZGzbxIiON3f9G7j3MSQY/JHOu9ys8MPxN4CvqU21xgyV7s3i9VDvPi695VZtJUZSFfvI4VPUY3XhEl
            mb5M70hv78TM4P4B/32wx9iNFehuqH3iqFN4MqxiIzh31lXGJhr6AAudfgSv3azT2JNWvAvRhTiaUeIh27fpsQPapM9mRjNcl5tBwxGE5h7VMNwq3KRJ
            /wDCd1+jIe1Vgy3lVMhcNlvv4E6cAeMhg37rpqZ/aJekd9QJdgo0urg4Wiis8UFF9Ktrhy7CFVvJhS//ZXNyuUU5/Q/lgq42z8Na/1KzfHAD+cgG8qEN
            5PGrygmbwfcnZsQMJX9DGpSqRVxVpmsWlx01g8sdtSiXVCMuO2um+xQfGcu4CictHdlHylXn5DLux9fUtYl7dDpfzS/jhOlqVcO36IGFQsEpnUGNwO99
            waXRBYcioa8rfRdLWqczfKem9N37cHnRsUvKBC7e/Gx5qWpX5x27ABtw7Eh+0cGlfSxfXFLlveWlUhVieOCgOFTMPw3pg/lZp4jy8MLzTgFOP75eWZib
            h70pMPc7pR+edcAchDOl8Tz0DjqVko2qk85cxam68CZGb5s6A/jRVFm7zgr07ZGiz9rPRVe926NVdgZjMrzyWFRlDuq8bcOzgOxBvac5TFLoe/29n785
            PPtQdoblQywf5ufLLKlxLqKpXy0HufQSalYNP+d4hbVP8/MsTngBK4J/kkbEiHcIr2X9UtAjqEGvMhHyVLWOyZS3Ht7HhEiyLMJ91WWXeQZ0JkTMKY0k
            r+J59DzNGVGCJmUHfcI6uVAY7IJmpPGz+q8mVHi8ogst//YJ1Z7GvQkV/N48oSrFbJQZnHo2yswmPTXVgideehMveOIjASfBGQEXAWcGnAHOCjgTXDTg
            LHBqXiIYg8CbXlp6962cXl5lM+7V68XWdCmrJTKQUE5LIjyXoN++z5kyBt7gLWLh7oywdU2uK7lMU1eMDpUri0vFvD0NiyuxqEyrjNsX6tDVvVtB+588
            D6KBpI99NtjnVs9nI+SzXLGQhBshn1M56a0ZDMuVHkmmbuQPYsIbhMGD0JNm8CDaAk651O5xJhtPeMbNwHjt9NiUloSNa4lva21d2zK9CdP9KVstQX/1
            4a9ltaQ+/MnceXj1HEZ0D1XpY3pBx6F1HeKQQnE43nZjxKH4k4PNbJLVD7Zkw0Imr+Vg2+j7Y/sfmH+WfgfJ+hL7ABYAAA==
        """.lines().joinToString("") { it.trim() }
    }
}
