/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graphfiles

import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataColumn
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.graph.ExperimentalGraphApi

/** The type that a file gives to an attribute: [ANY] if none, then that of its values. */
internal enum class Type { TEXT, BOOLEAN, INT, LONG, DOUBLE, ANY }

/** The values of an attribute as the texts of the file, by row. */
internal class Column(var name: String, var type: Type) {
    private val values = ArrayList<String?>()

    /** Whether one is a text for sure, in quotes. */
    var isText = false

    operator fun set(row: Int, value: String) {
        while (values.size <= row) values.add(null)
        values[row] = value
    }

    fun fill(rows: Int, default: String) {
        for (row in 0 until rows) if (row >= values.size || values[row] == null) set(row, default)
    }

    /** Takes values of the type [other] too: the wider one of two numbers, else a text. */
    fun widen(other: Type) {
        if (type != other) type = if (type in NUMBERS && other in NUMBERS) maxOf(type, other) else Type.TEXT
    }

    /** Whether all the values can be of the [type]. */
    fun accepts(type: Type): Boolean = type == Type.TEXT || !isText && values.all { it.isNullOrBlank() || valueOf(it, type) != null }

    /** With the [type], or the next one that takes all the values: whole numbers too large, a text among the numbers. */
    fun build(rows: Int): DataColumn<*> {
        while (values.size < rows) values.add(null)
        val types = when (type) {
            Type.TEXT -> emptyList()
            Type.BOOLEAN -> listOf(Type.BOOLEAN)
            else -> NUMBERS.dropWhile { it != type && type != Type.ANY }
        }
        val found = types.firstOrNull { accepts(it) } ?: return dataColumnOf(String::class, values)
        val kind = when (found) { Type.INT -> Int::class; Type.LONG -> Long::class; Type.DOUBLE -> Double::class; else -> Boolean::class }
        return dataColumnOf(kind, values.map { text -> text?.let { valueOf(it, found) } })
    }

    companion object {
        val NUMBERS = listOf(Type.INT, Type.LONG, Type.DOUBLE)

        fun valueOf(text: String, type: Type): Any? = text.trim().let {
            when (type) {
                Type.INT -> it.toIntOrNull()
                Type.LONG -> it.toLongOrNull()
                Type.DOUBLE -> doubleOf(it)
                Type.BOOLEAN -> when (it.lowercase()) { "true", "1" -> true; "false", "0" -> false; else -> null }
                else -> it
            }
        }

        /** A number as other tools write it: also NaN and INF, but nothing more that a platform may take for one ("0x10", "1f"). */
        fun doubleOf(text: String): Double? = when (text.lowercase()) {
            "nan", "+nan", "-nan" -> Double.NaN
            "inf", "+inf", "infinity", "+infinity" -> Double.POSITIVE_INFINITY
            "-inf", "-infinity" -> Double.NEGATIVE_INFINITY
            else -> if (text.isNotEmpty() && text.all { it in "0123456789.+-eE" }) text.toDoubleOrNull() else null
        }
    }
}

/** A table being read: the columns in the order they first appear. */
internal class Table(private vararg val reserved: String) {
    private val columns = LinkedHashMap<String, Column>()
    var rows = 0

    fun add(): Int = rows++

    fun column(name: String, type: Type): Column = columns.getOrPut(name) { Column(name, type) }

    operator fun get(name: String): Column? = columns[name]

    /** Gives the column [name] the name [new], in its place. */
    fun rename(name: String, new: String) {
        val all = columns.values.toList()
        columns.clear()
        for (column in all) {
            if (column.name == name) column.name = new
            columns[column.name] = column
        }
    }

    /** [name] unless a column is called so already, whatever the case, or kept for something else: then with a number. */
    fun unique(name: String, taken: Collection<String> = columns.keys): String = uniqueName(name) { new -> reserved.any { it.equals(new, ignoreCase = true) } || taken.any { it.equals(new, ignoreCase = true) } }

    private val names = HashMap<String, String>()

    /** The name of the column of an attribute by its [name] in the file, the same for the same name. */
    fun uniqueOf(name: String): String = names.getOrPut(name) { unique(name) }

    fun build(): ColumnStoreDataFrame<Int, String> = columnStoreOf(*columns.values.map { it.name to it.build(rows) }.toTypedArray())
}

internal fun uniqueName(name: String, isTaken: (String) -> Boolean): String =
    if (!isTaken(name)) name else generateSequence(2) { it + 1 }.map { "$name $it" }.first { !isTaken(it) }

/** A file being read: its nodes, its links, and which of these have a direction. */
@OptIn(ExperimentalGraphApi::class)
internal class Reading(nodeNames: List<String> = emptyList(), linkNames: List<String> = emptyList(), private val ids: Type = Type.TEXT) {
    val nodes = Table(GraphFile.ID, *nodeNames.toTypedArray())
    val links = Table(GraphFile.SOURCE, GraphFile.TARGET, GraphFile.DIRECTED, *linkNames.toTypedArray())
    private val id = nodes.column(GraphFile.ID, ids)
    private val source = links.column(GraphFile.SOURCE, ids)
    private val target = links.column(GraphFile.TARGET, ids)

    /** Of each link: null if the file does not say, then as [directedByDefault]. */
    private val directed = ArrayList<Boolean?>()
    var directedByDefault = false

    fun node(key: String): Int = nodes.add().also { id[it] = key }

    fun link(from: String, to: String, isDirected: Boolean?): Int = links.add().also {
        source[it] = from
        target[it] = to
        directed.add(isDirected)
    }

    fun file(): GraphFile {
        val all = directed.map { it ?: directedByDefault }
        val some = all.any { it }
        val isMixed = some && all.any { !it }
        if (isMixed) links.column(GraphFile.DIRECTED, Type.BOOLEAN).let { column -> all.forEachIndexed { row, value -> column[row] = value.toString() } }
        // the keys of the nodes and the ends of the links of one type, or they would not be the same
        val keys = listOf(id, source, target)
        if (ids == Type.ANY) listOf(Type.INT, Type.LONG, Type.TEXT).first { type -> keys.all { it.accepts(type) } }.let { type -> keys.forEach { it.type = type } }
        return GraphFile(nodes.build(), links.build(), if (all.isEmpty()) directedByDefault else some)
    }
}
