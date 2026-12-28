/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graphfiles

import org.molap.graph.ExperimentalGraphApi
import org.molap.graphfiles.Written.Companion.named
import org.molap.network.Network

/**
 * Reads a GML file (Graph Modelling Language), as of igraph, NetworkX, Gephi or yEd. The nodes have the `id` of the file as their
 * key, a whole number in most files, and their name in a column `Label`. The position in their graphics is in the columns `X` and `Y`, other lists inside a node or an
 * edge are left out.
 *
 * @throws IllegalArgumentException if the text is no GML
 */
@ExperimentalGraphApi
fun readGml(text: String): GraphFile = GmlReader(text.removePrefix("\uFEFF")).read()

/** Reads a GML file from its [bytes], in UTF-8 or else in ISO-8859-1: see the other [readGml]. */
@ExperimentalGraphApi
fun readGml(bytes: ByteArray): GraphFile = GmlReader(textOf(bytes)).read()

@OptIn(ExperimentalGraphApi::class)
private class GmlReader(private val text: String) {
    private val reading = Reading(listOf(GraphFile.LABEL, GraphFile.X, GraphFile.Y), listOf(GraphFile.LABEL), Type.ANY)
    private var at = 0

    /** The word last read: a key, a value, or a bracket. */
    private var word = ""
    private var isQuoted = false

    fun read(): GraphFile {
        var hasGraph = false
        while (next()) {
            val key = key()
            value()
            if (key == "graph" && isOpen() && !hasGraph) {
                hasGraph = true
                graph()
            } else skip()
        }
        require(hasGraph) { "Not a GML file: it has no graph" }
        return reading.file()
    }

    private fun graph() = entries { key ->
        when {
            key == "node" && isOpen() -> element(reading.nodes, listOf("id")) { keys -> reading.node(keys[0]) }
            key == "edge" && isOpen() -> element(reading.links, listOf("source", "target")) { keys -> reading.link(keys[0], keys[1], null) }
            key == "directed" && !isOpen() -> reading.directedByDefault = word.trim() == "1"
            else -> skip()
        }
    }

    /** A node or an edge, its row made by [add] of the values of the [required] keys, wherever these are in it. */
    private fun element(table: Table, required: List<String>, add: (List<String>) -> Int) {
        val start = at
        val found = arrayOfNulls<String>(required.size)
        val names = ArrayList<String>()
        val values = ArrayList<String>()
        val quoted = ArrayList<Boolean>()
        fun keep(name: String) { names.add(name); values.add(word); quoted.add(isQuoted) }
        entries { key ->
            val k = required.indexOf(key)
            when {
                key == "graphics" && isOpen() -> entries { inner -> if (table === reading.nodes && !isOpen() && !isQuoted && (inner == "x" || inner == "y")) keep("graphics $inner") else skip() }
                isOpen() -> skip()
                k >= 0 -> {
                    found[k] = word
                    // "01" is not 1, and "" is not nothing
                    if (isQuoted && word.toLongOrNull()?.toString() != word) reading.nodes[GraphFile.ID]?.isText = true
                }
                else -> keep(key)
            }
        }
        val missing = found.indexOf(null)
        if (missing >= 0) fail("a ${if (table === reading.nodes) "node" else "edge"} without ${required[missing]}", start)
        val row = add(found.map { it!! })
        for (i in names.indices) {
            val column = when (names[i]) {
                "graphics x" -> table.column(GraphFile.X, Type.DOUBLE)
                "graphics y" -> table.column(GraphFile.Y, Type.DOUBLE)
                "label" -> table.column(GraphFile.LABEL, Type.ANY)
                else -> table.column(table.uniqueOf(names[i]), Type.ANY)
            }
            column[row] = values[i]
            // NetworkX writes a whole number of more than 32 bits in quotes: a weight is a number still
                    val isWeight = table === reading.links && names[i].equals(GraphFile.WEIGHT, ignoreCase = true) && values[i].toIntOrNull() == null && values[i].toLongOrNull() != null
                    if (quoted[i] && !isWeight) column.isText = true
        }
    }

    /** Calls [action] for each key of the list that is open, with its value as the [word], to the end of the list. */
    private inline fun entries(action: (String) -> Unit) {
        while (true) {
            if (!next()) fail("a list is not closed")
            if (word == "]" && !isQuoted) return
            val key = key()
            value()
            action(key)
        }
    }

    private fun key(): String {
        if (isQuoted || word == "[" || word == "]") fail("a key expected, not $word")
        return word
    }

    private fun value() {
        if (!next()) fail("a key without a value")
        if (word == "]" && !isQuoted) fail("a key without a value")
    }

    private fun isOpen() = word == "[" && !isQuoted

    /** Passes over the value last read: a list to its end. */
    private fun skip() {
        if (!isOpen()) return
        var depth = 1
        while (depth > 0) {
            if (!next()) fail("a list is not closed")
            if (!isQuoted && word == "[") depth++ else if (!isQuoted && word == "]") depth--
        }
    }

    private fun next(): Boolean {
        while (at < text.length) {
            val c = text[at]
            if (c.isWhitespace()) at++
            // a comment, to the end of its line
            else if (c == '#') { while (at < text.length && text[at] != '\n' && text[at] != '\r') at++ }
            else break
        }
        if (at == text.length) return false
        val start = at
        isQuoted = text[at] == '"'
        when {
            isQuoted -> {
                val end = text.indexOf('"', at + 1)
                if (end < 0) fail("a text without its closing quote")
                word = decoded(text.substring(at + 1, end))
                at = end + 1
            }
            text[at] == '[' || text[at] == ']' -> word = text[at++].toString()
            else -> {
                while (at < text.length && !text[at].isWhitespace() && text[at] != '[' && text[at] != ']' && text[at] != '"') at++
                word = text.substring(start, at)
            }
        }
        return true
    }

    private fun decoded(value: String): String = if ('&' !in value) value else ENTITY.replace(value) { match ->
        when (val name = match.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> "\u00A0"
            else -> {
                val code = if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()
                when {
                    code == null || code !in 1..0x10FFFF -> match.value
                    code < 0x10000 -> code.toChar().toString()
                    else -> charArrayOf((0xD800 + (code - 0x10000 shr 10)).toChar(), (0xDC00 + (code - 0x10000 and 0x3FF)).toChar()).concatToString()
                }
            }
        }
    }

    private fun fail(message: String, position: Int = at): Nothing =
        throw IllegalArgumentException("Line ${text.substring(0, minOf(position, text.length)).count { it == '\n' } + 1} of the GML file: $message")

    private companion object {
        val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);")
    }
}

/**
 * The network as GML, for igraph, NetworkX, Gephi, yEd and others. The key of each node is its `label`; it is also its `id` if the keys are
 * whole numbers from 0, else the nodes are numbered. The other columns are attributes, the weight of the network `weight`. Their names
 * keep only letters, digits and underscores, which is all that the format allows, true and false become 1 and 0, and whole numbers
 * of more than 32 bits a text, but a decimal number if they are the weight.
 *
 * Empty values are left out, and so are NaN and the infinite numbers. Links without a node at one of their ends are left out too.
 * The format has only the characters of ASCII, the others are written as `&#252;`, which Gephi and igraph do not read back: take
 * [toGexf] for Gephi and [toGraphml] for igraph.
 */
@ExperimentalGraphApi
fun <C> Network<C>.toGml(): String {
    val file = Written(this)
    val isNumbered = file.keys.indices.all { row -> file.keyColumn[row].let { it is Int && it >= 0 || it is Long && it in 0..Int.MAX_VALUE } }
    val x = file.nodes.named(GraphFile.X, Type.INT, Type.LONG, Type.DOUBLE)
    val y = file.nodes.named(GraphFile.Y, Type.INT, Type.LONG, Type.DOUBLE)
    val isPlaced = x != null && y != null
    val nodes = named(file.nodes.filter { !(isPlaced && (it === x || it === y)) }, "id", "label", "graphics")
    // of NetworkX: it refuses two links between the same nodes without `multigraph`, and tells them apart by their `key`
    val isMultigraph = file.hasParallelLinks(isDirected)
    val links = named(file.linksWithoutWeight, "source", "target", "weight", "graphics", *(if (isMultigraph) arrayOf("key") else emptyArray()))
    return buildString {
        fun values(attributes: List<Pair<String, Attribute>>, row: Int) {
            for ((name, attribute) in attributes) attribute.text(row)?.let { append("    ").append(name).append(' ').appendGml(it, attribute.type).append('\n') }
        }
        fun id(row: Int): String = if (isNumbered) file.keys[row] else row.toString()
        append("graph [\n  directed ").append(if (isDirected) 1 else 0).append('\n')
        if (isMultigraph) append("  multigraph 1\n")
        for (row in file.keys.indices) {
            append("  node [\n    id ").append(id(row)).append("\n    label ").appendGml(file.keys[row], Type.TEXT).append('\n')
            values(nodes, row)
            val left = x?.text(row)
            val top = y?.text(row)
            if (isPlaced && (left != null || top != null)) {
                append("    graphics [")
                left?.let { append(" x ").appendGml(it, Type.DOUBLE) }
                top?.let { append(" y ").appendGml(it, Type.DOUBLE) }
                append(" ]\n")
            }
            append("  ]\n")
        }
        file.forEachLink { row, from, to ->
            append("  edge [\n    source ").append(id(from)).append("\n    target ").append(id(to)).append('\n')
            file.weight?.text(row)?.let { append("    weight ").appendGml(it, if (file.weight.type == Type.INT || it.toIntOrNull() != null) Type.INT else Type.DOUBLE).append('\n') }
            values(links, row)
            append("  ]\n")
        }
        append("]\n")
    }
}

/** The [attributes] by names that GML allows, none of them twice nor [taken]. */
private fun named(attributes: List<Attribute>, vararg taken: String): List<Pair<String, Attribute>> {
    val names = taken.toHashSet()
    return attributes.map { attribute ->
        val letters = attribute.name.map { if (it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9') it else '_' }.joinToString("")
        val name = if (letters.firstOrNull()?.isLetter() == true) letters else "a$letters"
        (if (name !in names) name else generateSequence(2) { it + 1 }.map { "$name$it" }.first { it !in names }).also { names.add(it) } to attribute
    }
}

private fun StringBuilder.appendGml(value: String, type: Type): StringBuilder {
    when {
        type == Type.INT -> return append(value)
        type == Type.LONG && value.toIntOrNull() != null -> return append(value)
        type == Type.BOOLEAN -> return append(if (value == "true") '1' else '0')
        type == Type.DOUBLE -> {
            // always with a point, which JavaScript leaves out: "5", "1e+21"
            val exponent = value.indexOfAny(charArrayOf('e', 'E')).let { if (it < 0) value.length else it }
            return append(value, 0, exponent).append(if ('.' in value) "" else ".0").append(value, exponent, value.length)
        }
    }
    append('"')
    var i = 0
    while (i < value.length) {
        val c = value[i++]
        when {
            c == '&' -> append("&amp;")
            c == '"' -> append("&quot;")
            // NetworkX fails at a line with nothing in it
            c == '\n' && value.substring(0, i - 1).substringAfterLast('\n').isBlank() -> append("&#10;")
            c in ' '..'~' || c == '\n' || c == '\t' -> append(c)
            c.isHighSurrogate() && i < value.length && value[i].isLowSurrogate() -> append("&#").append(0x10000 + (c.code - 0xD800 shl 10) + (value[i++].code - 0xDC00)).append(';')
            c < ' ' || c.isSurrogate() -> append("&#65533;")
            else -> append("&#").append(c.code).append(';')
        }
    }
    return append('"')
}
