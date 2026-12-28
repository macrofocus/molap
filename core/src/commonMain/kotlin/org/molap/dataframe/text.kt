/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.reflect.KClass

/**
 * The short name of the type of the values of a column: `f64`, `f32`, `i64`, `i32`, `i16`, `i8`, `bool`, `str`,
 * `date`, `datetime`, `instant`, `time`, `geometry`, `list`, or the simple name of the class in lower case.
 */
fun columnTypeName(type: KClass<*>?): String = when (type) {
    null -> "object"
    Double::class -> "f64"
    Float::class -> "f32"
    Long::class -> "i64"
    Int::class -> "i32"
    Short::class -> "i16"
    Byte::class -> "i8"
    Boolean::class -> "bool"
    String::class -> "str"
    Any::class -> "object"
    List::class -> "list"
    else -> when (val name = type.simpleName) {
        null -> "object"
        "LocalDate" -> "date"
        "LocalDateTime" -> "datetime"
        "Instant" -> "instant"
        "LocalTime" -> "time"
        "DateTimeTz" -> "datetime[tz]"
        else -> if (name.endsWith("Geometry") || name in GEOMETRIES) "geometry" else name.lowercase()
    }
}

private val GEOMETRIES = setOf("Point", "LineString", "LinearRing", "Polygon", "MultiPoint", "MultiLineString", "MultiPolygon")

/**
 * The data frame as a table of text: its shape, the names and types of its columns, then its first and last rows
 * ([maxRows] in all, `…` between), values longer than [maxWidth] characters cut. For the console and notebooks
 * without HTML; [toHtml] renders it as HTML.
 */
fun DataFrame<*, *, *>.toText(maxRows: Int = 10, maxWidth: Int = 32): String {
    @Suppress("UNCHECKED_CAST")
    val frame = this as DataFrame<Any?, Any?, Any?>
    val keys = frame.columns().toList()
    val n = frame.rowCount
    val shown: List<Int?> = if (n <= maxRows) (0 until n).toList() else {
        val head = (maxRows + 1) / 2
        (0 until head).toList() + listOf(null) + ((n - (maxRows - head)) until n).toList()
    }
    fun cut(s: String) = if (s.length <= maxWidth) s else s.take(maxWidth - 1) + "…"
    val names = keys.map { cut(frame.getColumnName(it) ?: it.toString()) }
    val types = keys.map { columnTypeName(frame.getColumnClass(it)) }
    val cells = shown.map { r ->
        if (r == null) keys.map { "…" } else {
            val row = frame.getRowKey(r)
            keys.map { cut(format(frame.getValueAt(row, it), frame.getColumnClass(it))) }
        }
    }
    val widths = keys.indices.map { c -> maxOf(names[c].length, types[c].length, cells.maxOfOrNull { it[c].length } ?: 0) }
    val numeric = keys.map { frame.getColumnClass(it).let { t -> t == Double::class || t == Float::class || t == Int::class || t == Long::class || t == Short::class || t == Byte::class } }
    val out = StringBuilder()
    out.append("shape: (").append(n).append(", ").append(keys.size).append(")\n")
    if (keys.isEmpty()) return out.toString()
    fun line(left: String, fill: Char, middle: String, right: String) {
        out.append(left)
        widths.forEachIndexed { c, w ->
            if (c > 0) out.append(middle)
            repeat(w + 2) { out.append(fill) }
        }
        out.append(right).append('\n')
    }
    fun row(values: List<String>, alignRight: List<Boolean>) {
        out.append('│')
        values.forEachIndexed { c, v ->
            if (c > 0) out.append('│')
            out.append(' ')
            if (alignRight[c]) out.append(v.padStart(widths[c])) else out.append(v.padEnd(widths[c]))
            out.append(' ')
        }
        out.append("│\n")
    }
    val left = keys.map { false }
    line("┌", '─', "┬", "┐")
    row(names, left)
    row(types, left)
    line("├", '─', "┼", "┤")
    cells.forEach { row(it, numeric) }
    line("└", '─', "┴", "┘")
    return out.toString()
}

private fun format(value: Any?, type: KClass<*>?): String = when {
    value == null -> "null"
    // on JS, the integers are numbers as the doubles are
    type == Int::class || type == Long::class || type == Short::class || type == Byte::class -> if (value is Number) value.toLong().toString() else value.toString()
    value is Double -> if (value == kotlin.math.floor(value) && !value.isInfinite() && kotlin.math.abs(value) < 1e15) "${value.toLong()}.0" else value.toString()
    value is String -> value
    value is ByteArray -> "<${value.size} bytes>"
    else -> value.toString()
}
