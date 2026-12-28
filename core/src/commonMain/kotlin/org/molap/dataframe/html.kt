/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/**
 * The data frame as an HTML table (for notebooks, reports): the names and classes of the columns as headings, the
 * first [maxRows] rows (then a line saying how many more), the texts escaped, numbers right-aligned, null shown as
 * such; styled lightly and legibly in light and dark themes.
 */
fun DataFrame<*, *, *>.toHtml(maxRows: Int = 20): String {
    @Suppress("UNCHECKED_CAST")
    val frame = this as DataFrame<*, Any?, *>
    val columns = frame.columns().toList()
    val shown = minOf(maxRows, frame.rowCount)
    val values = columns.map { frame.readValues(it) }
    return buildString {
        append("<table class=\"molap\" style=\"border-collapse:collapse;font:12px system-ui,sans-serif\">")
        append("<thead><tr>")
        for (column in columns) {
            append("<th style=\"text-align:left;padding:2px 8px;border-bottom:1px solid #8888\">")
            append(escapeHtml(frame.getColumnName(column) ?: column.toString()))
            append("<br><span style=\"font-weight:normal;opacity:.6\">").append(escapeHtml(frame.getColumnClass(column).simpleName ?: "?")).append("</span></th>")
        }
        append("</tr></thead><tbody>")
        for (r in 0 until shown) {
            append("<tr>")
            for (c in columns.indices) {
                val v = values[c][r]
                append("<td style=\"padding:2px 8px;").append(if (v is Number) "text-align:right" else "text-align:left").append("\">")
                if (v == null) append("<span style=\"opacity:.45\">null</span>") else append(escapeHtml(v.toString()))
                append("</td>")
            }
            append("</tr>")
        }
        append("</tbody></table>")
        if (frame.rowCount > shown) append("<p style=\"font:12px system-ui,sans-serif;opacity:.6\">").append(shown).append(" of ").append(frame.rowCount).append(" rows</p>")
    }
}

private fun escapeHtml(text: String): String {
    if (text.none { it == '<' || it == '>' || it == '&' || it == '"' }) return text
    return buildString {
        for (ch in text) append(when (ch) { '<' -> "&lt;"; '>' -> "&gt;"; '&' -> "&amp;"; '"' -> "&quot;"; else -> ch })
    }
}
