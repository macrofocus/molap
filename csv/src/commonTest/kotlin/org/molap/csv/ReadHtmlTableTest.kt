/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import org.molap.dataframe.DataFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The tables of HTML pages and of the HTML that browsers and Excel copy, as HTMLTableDataSource of the Java versions. */
class ReadHtmlTableTest {
    /** A page as Wikipedia's: a small layout table, the table of data with footnotes, separators and entities. */
    @Test
    fun theLargestTableOfAPage() {
        val html = """
            <html><head><title>Cities</title><style>td { color: red }</style><script>var t = "<table><tr><td>x</td></tr></table>";</script></head>
            <body><table class="nav"><tr><td>Home</td><td>About</td></tr></table>
            <table class="wikitable">
              <caption>Largest cities</caption>
              <tr><th>City<sup>[1]</sup></th><th>Population [a]</th><th colspan="2">Change</th><th>Country</th></tr>
              <tr><td><a href="/wiki/Z%C3%BCrich">Z&uuml;rich &amp; region</a></td><td>1,234,567</td><td>12.5%</td><td>&minus;3</td><td>Switzerland</td></tr>
              <tr><td>São&nbsp;Paulo<br>City</td><td>11,451,245<sup>[2]</sup></td><td>-0.4 %</td><td>+7</td><td>Brazil, South America</td></tr>
              <tr><th colspan="5">Section</th></tr>
              <tr><td>Nowhere</td><td></td><td></td><td></td><td>&#x1F30D; &#233;</td></tr>
            </table></body></html>
        """.trimIndent()
        val df = DataFrame.readHtmlTable(html)
        assertEquals(listOf("City", "Population", "Change", "Column 4", "Country"), df.columns().toList())
        assertEquals(3, df.rowCount)
        assertEquals(1234567, df.getValueAt(0, "Population"))
        assertEquals(11451245, df.getValueAt(1, "Population"))
        assertEquals(12.5, df.getValueAt(0, "Change"))
        assertEquals(-0.4, df.getValueAt(1, "Change"))
        assertEquals(-3, df.getValueAt(0, "Column 4"))
        assertEquals(7, df.getValueAt(1, "Column 4"))
        assertEquals("Z&uuml;rich & region", df.getValueAt(0, "City"), "an entity not known kept as it is")
        assertEquals("São Paulo City", df.getValueAt(1, "City"))
        assertEquals("Brazil, South America", df.getValueAt(1, "Country"), "a comma of text kept")
        assertEquals(null, df.getValueAt(2, "Population"))
        assertEquals("🌍 é", df.getValueAt(2, "Country"))
    }

    /** The HTML Excel copies: no header cells (the names in the first row), styles and conditional comments. */
    @Test
    fun theHtmlOfExcel() {
        val html = """
            Version:0.9
            StartHTML:0000000105
            <html xmlns:o="urn:schemas-microsoft-com:office:office"><head><style><!--td {mso-number-format:General;}--></style></head>
            <body><!--StartFragment--><table border=0 cellpadding=0 cellspacing=0 width=200>
            <!--[if gte mso 9]><xml>whatever</xml><![endif]-->
             <tr height=20><td height=20 width=100>Name</td><td width=100 class=xl65>Value</td></tr>
             <tr height=20><td height=20>a &lt; b</td><td align=right>1.5</td></tr>
             <tr height=20><td height=20>"quoted"</td><td align=right>2</td></tr>
            </table><!--EndFragment--></body></html>
        """.trimIndent()
        assertTrue(hasHtmlTable(html))
        val df = DataFrame.readHtmlTable(html)
        assertEquals(listOf("Name", "Value"), df.columns().toList())
        assertEquals(2, df.rowCount)
        assertEquals("a < b", df.getValueAt(0, "Name"))
        assertEquals("\"quoted\"", df.getValueAt(1, "Name"))
        assertEquals(Double::class, df.getColumnClass("Value"))
        assertEquals(2.0, df.getValueAt(1, "Value"))
    }

    @Test
    fun noTable() {
        assertFalse(hasHtmlTable("<p>Hello <b>world</b></p>"))
        assertFalse(hasHtmlTable("<table></table>"))
        assertFailsWith<IllegalArgumentException> { DataFrame.readHtmlTable("<p>No table</p>") }
    }
}
