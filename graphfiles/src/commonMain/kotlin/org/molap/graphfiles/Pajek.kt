/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graphfiles

import org.molap.graph.ExperimentalGraphApi
import org.molap.network.Network

/**
 * Reads a network of Pajek (`.net`), also the first one of a project (`.paj`). The nodes have the number of the file as their
 * key, and their name in a column `Label`. Arcs have a direction, edges have none. The kinds of links, if the file has several, are in a
 * column `Relation`. Partitions, vectors and times are left out.
 *
 * @throws IllegalArgumentException if the text is no network of Pajek
 */
@ExperimentalGraphApi
fun readPajek(text: String): GraphFile = pajek(text.removePrefix("\uFEFF"))

/** Reads a network of Pajek from the [bytes] of the file, in UTF-8 or else in ISO-8859-1: see the other [readPajek]. */
@ExperimentalGraphApi
fun readPajek(bytes: ByteArray): GraphFile = pajek(textOf(bytes))

/** The words of a line, those in quotes as one. */
private class Words {
    val texts = ArrayList<String>()
    private val quoted = ArrayList<Boolean>()
    val size: Int get() = texts.size

    /** Whether a backslash stands before a quote and a backslash in quotes, as NetworkX writes them. */
    var isEscaped = false

    fun read(line: String) {
        texts.clear()
        quoted.clear()
        var i = 0
        while (true) {
            while (i < line.length && line[i].isWhitespace()) i++
            if (i == line.length) return
            val isQuoted = line[i] == '"'
            val escapedEnd = if (isQuoted && isEscaped) escapedEnd(line, i + 1) else -1
            if (escapedEnd >= 0) {
                texts.add(line.substring(i + 1, escapedEnd).replace(ESCAPED, "$1"))
                quoted.add(true)
                i = escapedEnd + 1
                continue
            }
            val start = if (isQuoted) ++i else i
            while (i < line.length && (if (isQuoted) line[i] != '"' else !line[i].isWhitespace())) i++
            // igraph writes a quote so
            texts.add(line.substring(start, i).let { if (isQuoted) it.replace("&#34;", "\"") else it })
            quoted.add(isQuoted)
            if (isQuoted && i < line.length) i++
        }
    }

    fun removeFirst(): String {
        quoted.removeAt(0)
        return texts.removeAt(0)
    }

    operator fun get(i: Int): String = texts[i]
    fun isQuoted(i: Int): Boolean = quoted[i]
    fun number(i: Int): Double? = if (i < size && !isQuoted(i)) Column.doubleOf(texts[i]) else null
}

private val ESCAPED = Regex("\\\\([\\\\\"])")

/**
 * Where the text in quotes from [start] ends if it is written as NetworkX does, a quote and a backslash with a backslash before them; -1 if
 * not, as in most files, where a backslash is one.
 */
private fun escapedEnd(line: String, start: Int): Int {
    var i = start
    var isEscaped = false
    while (i < line.length && line[i] != '"') {
        if (line[i] == '\\') {
            if (i + 1 == line.length || line[i + 1] != '\\' && line[i + 1] != '"') return -1
            isEscaped = true
            i++
        }
        i++
    }
    return if (isEscaped && i < line.length && (i + 1 == line.length || line[i + 1].isWhitespace())) i else -1
}

/** What a project has beside networks, with *Vertices of their own. */
private val OTHERS = setOf("*partition", "*vector", "*permutation", "*cluster", "*hierarchy")

private enum class Section { NODES, ARCS, EDGES, ARCS_LIST, EDGES_LIST, MATRIX, OTHER }

private val SHAPES = setOf("ellipse", "box", "diamond", "triangle", "cross", "empty", "house", "man", "woman")

@OptIn(ExperimentalGraphApi::class)
private fun pajek(text: String): GraphFile {
    val reading = Reading(listOf(GraphFile.LABEL, GraphFile.X, GraphFile.Y, "Z", "Shape"), listOf(GraphFile.WEIGHT, "Relation"), Type.INT)
    val words = Words()
    var section = Section.OTHER
    var count = -1
    // of a network between two kinds of nodes: how many are of the first
    var first = 0
    var relation: String? = null
    var isOther = false
    var cell = 0
    var number = 0
    fun fail(message: String): Nothing = throw IllegalArgumentException("Line $number of the Pajek file: $message")
    fun node(word: String): String {
        val node = word.toIntOrNull()
        if (node == null || node !in 1..count) fail("no node $word, the nodes are 1 to $count")
        return node.toString()
    }
    // pairs of a name and a value, as the colours of Pajek or the attributes of NetworkX
    fun pairs(table: Table, row: Int, from: Int) {
        var i = from
        while (i + 1 < words.size && !words[i].startsWith('[')) {
            val column = table.column(table.uniqueOf(words[i]), Type.ANY)
            column[row] = words[i + 1]
            if (words.isQuoted(i + 1)) column.isText = true
            i += 2
        }
    }
    fun link(from: String, to: String, isDirected: Boolean): Int = reading.link(from, to, isDirected).also { row -> relation?.let { reading.links.column("Relation", Type.TEXT)[row] = it } }

    for (line in text.lineSequence()) {
        number++
        words.read(line)
        if (words.size == 0 || words[0].startsWith('%')) continue
        if (words[0].startsWith('*') && !words.isQuoted(0)) {
            // `*Arcs :2 "asks"`, also without the space
            val colon = words[0].indexOf(':')
            val name = (if (colon < 0) words[0] else words[0].substring(0, colon)).lowercase()
            // the next network of a project
            if (count >= 0 && (name == "*network" || name == "*vertices")) break
            if (name in OTHERS) isOther = true else if (name == "*network") isOther = false
            // the only one to write it in lower case is NetworkX
            if (name == "*vertices") words.isEscaped = words[0] == "*vertices"
            section = if (isOther) Section.OTHER else when (name) {
                "*vertices" -> Section.NODES
                "*arcs" -> Section.ARCS
                "*edges" -> Section.EDGES
                "*arcslist" -> Section.ARCS_LIST
                "*edgeslist" -> Section.EDGES_LIST
                "*matrix" -> Section.MATRIX
                else -> Section.OTHER
            }
            if (section == Section.NODES) {
                count = words.texts.getOrNull(1)?.toIntOrNull()?.takeIf { it >= 0 } ?: fail("*Vertices without the number of nodes")
                first = words.texts.getOrNull(2)?.toIntOrNull() ?: 0
                for (node in 1..count) reading.node(node.toString())
            } else if (section != Section.OTHER && count < 0) fail("${words[0]} before *Vertices")
            cell = 0
            relation = when {
                colon >= 0 -> words.texts.getOrNull(1) ?: words[0].substring(colon + 1)
                words.size > 1 && words[1].startsWith(':') -> words.texts.getOrNull(2) ?: words[1].drop(1)
                else -> null
            }
            continue
        }
        when (section) {
            Section.NODES -> {
                val row = node(words[0]).toInt() - 1
                if (words.size > 1) reading.nodes.column(GraphFile.LABEL, Type.TEXT)[row] = words[1]
                var i = 2
                for (name in listOf(GraphFile.X, GraphFile.Y, "Z")) if (i < words.size && words.number(i) != null) reading.nodes.column(name, Type.DOUBLE)[row] = words[i++]
                if (i < words.size && words[i].lowercase() in SHAPES) reading.nodes.column("Shape", Type.TEXT)[row] = words[i++]
                pairs(reading.nodes, row, i)
            }
            Section.ARCS, Section.EDGES -> {
                // `2: 1 3`, a link of the relation 2
                val own = if (words[0].endsWith(':') && !words.isQuoted(0)) words.removeFirst().dropLast(1) else null
                if (words.size < 2) fail("a link needs two nodes")
                val row = link(node(words[0]), node(words[1]), section == Section.ARCS)
                if (own != null) reading.links.column("Relation", Type.TEXT)[row] = own
                val hasWeight = words.number(2) != null
                if (hasWeight) reading.links.column(GraphFile.WEIGHT, Type.DOUBLE)[row] = words[2]
                pairs(reading.links, row, if (hasWeight) 3 else 2)
            }
            Section.ARCS_LIST, Section.EDGES_LIST -> {
                val from = node(words[0])
                for (i in 1 until words.size) link(from, node(words[i]), section == Section.ARCS_LIST)
            }
            Section.MATRIX -> {
                val rows = if (first > 0) first else count
                val columns = if (first > 0) count - first else count
                for (i in 0 until words.size) {
                    val weight = words.number(i) ?: fail("no number: ${words[i]}")
                    if (cell >= rows.toLong() * columns) fail("more than $rows times $columns numbers in the matrix")
                    if (weight != 0.0) {
                        val row = link((cell / columns + 1).toString(), (cell % columns + 1 + first).toString(), first == 0)
                        reading.links.column(GraphFile.WEIGHT, Type.DOUBLE)[row] = words[i]
                    }
                    cell++
                }
            }
            Section.OTHER -> {}
        }
    }
    require(count >= 0) { "Not a Pajek file: it has no *Vertices" }
    reading.directedByDefault = false
    reading.links[GraphFile.WEIGHT]?.fill(reading.links.rows, "1")
    return reading.file()
}

/**
 * The network as a Pajek file (`.net`), for Pajek, Gephi, NetworkX, igraph and others: the nodes numbered from 1, with their key as
 * their name, and the links with the weight of the network, 0 where it is empty, NaN or infinite, and 1 if the network has none. The format has no place for the other columns. A
 * quote in a key becomes an apostrophe and a line break a space, as there is no way to write them.
 *
 * Links without a node at one of their ends are left out.
 *
 * NetworkX takes a backslash in a key for an escape, and refuses a file with a key that ends in one: take [toGraphml] for it.
 */
@ExperimentalGraphApi
fun <C> Network<C>.toPajek(): String {
    val file = Written(this)
    return buildString {
        append("*Vertices ").append(file.keys.size).append('\n')
        for (row in file.keys.indices) {
            append(row + 1).append(" \"")
            for (c in file.keys[row]) append(when { c == '"' -> '\''; c < ' ' || c == '\u0085' || c == '\u2028' || c == '\u2029' -> ' '; else -> c })
            append("\"\n")
        }
        append(if (isDirected) "*Arcs\n" else "*Edges\n")
        file.forEachLink { row, from, to ->
            append(from + 1).append(' ').append(to + 1).append(' ').append(if (file.weight == null) "1" else file.weight.text(row) ?: "0").append('\n')
        }
    }
}
