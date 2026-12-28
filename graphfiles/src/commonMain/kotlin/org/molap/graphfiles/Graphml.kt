/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(InternalMolapApi::class)

package org.molap.graphfiles

import org.molap.dataframe.InternalMolapApi
import org.molap.graph.ExperimentalGraphApi
import org.molap.network.Network
import org.molap.xml.XmlReader

/**
 * Reads a GraphML file, as of yEd, Gephi, NetworkX or igraph. The nodes of groups, the graphs inside nodes, are read into the
 * same tables. Ports, hyperedges, the ids of edges and the graphics of yEd are left out.
 *
 * @throws IllegalArgumentException if the text is no GraphML
 */
@ExperimentalGraphApi
fun readGraphml(text: String): GraphFile = graphml(text.encodeToByteArray())

/** Reads a GraphML file from its [bytes], in the encoding that it declares: see the other [readGraphml]. */
@ExperimentalGraphApi
fun readGraphml(bytes: ByteArray): GraphFile = graphml(xmlInUtf8(bytes))

/** An element that is open: a node, a link, or a graph with neither. */
internal class Open(val depth: Int, val table: Table?, val row: Int, val directed: Boolean)

/** Reads to the first element, which must be of the [name]. */
internal fun rootOf(bytes: ByteArray, name: String, kind: String): XmlReader {
    val reader = XmlReader(bytes, isStrict = true)
    while (true) when (reader.next()) {
        XmlReader.START -> {
            require(reader.isNamed(name)) { "Not a $kind file: <${reader.name}>" }
            return reader
        }
        XmlReader.EOF -> throw IllegalArgumentException("Not a $kind file: it has no element")
    }
}

/** Whether the file goes on, with an event. */
internal fun XmlReader.goesOn(kind: String): Int {
    val event = next()
    require(event != XmlReader.EOF || depth == 0) { "The $kind file ends too early, $depth elements are open" }
    require(event != XmlReader.START || depth > 1) { "Something follows the end of the $kind file: <$name>" }
    return event
}

private class Key(val name: String, val type: Type, val default: String?)

@OptIn(ExperimentalGraphApi::class)
private fun graphml(bytes: ByteArray): GraphFile {
    val reading = Reading()
    val nodeKeys = LinkedHashMap<String, Key>()
    val linkKeys = LinkedHashMap<String, Key>()
    // the attributes first, wherever they are
    val keys = rootOf(bytes, "graphml", "GraphML")
    while (true) {
        val event = keys.goesOn("GraphML")
        if (event == XmlReader.EOF) break
        if (event != XmlReader.START) continue
        if (!keys.isNamed("key")) { keys.skipElement(); continue }
        val id = keys.attribute("id")
        val name = keys.attribute("attr.name")?.takeIf { it.isNotBlank() } ?: id
        // without `for`, of all the elements
        val of = keys.attribute("for") ?: "all"
        val type = when (keys.attribute("attr.type")) { "int" -> Type.INT; "long" -> Type.LONG; "float", "double" -> Type.DOUBLE; "boolean" -> Type.BOOLEAN; else -> Type.TEXT }
        val default = keys.childText("default")
        if (id == null || name == null) continue
        // one column for the keys of one name: NetworkX has a key for the whole numbers of an attribute and one for the others
        for ((which, map, table) in listOf(Triple("node", nodeKeys, reading.nodes), Triple("edge", linkKeys, reading.links))) {
            if (of == which || of == "all") map[id] = Key(table.uniqueOf(name).also { table.column(it, type).widen(type) }, type, default)
        }
    }

    val reader = rootOf(bytes, "graphml", "GraphML")
    val open = ArrayDeque<Open>()
    var graphs = 0
    fun start(table: Table, row: Int, directed: Boolean, keys: Map<String, Key>) {
        for (key in keys.values) if (key.default != null) table.column(key.name, key.type)[row] = key.default
        open.addLast(Open(reader.depth, table, row, directed))
    }
    while (true) when (reader.goesOn("GraphML")) {
        XmlReader.EOF -> break
        XmlReader.END -> if (open.lastOrNull()?.depth == reader.depth + 1) open.removeLast()
        XmlReader.START -> {
            val parent = open.lastOrNull()
            when {
                reader.isNamed("graph") -> {
                    val directed = reader.attribute("edgedefault") != "undirected"
                    if (graphs++ == 0) reading.directedByDefault = directed
                    open.addLast(Open(reader.depth, null, 0, directed))
                }
                parent == null -> reader.skipElement()
                parent.table != null -> {
                    val id = if (reader.isNamed("data")) reader.attribute("key") else null
                    val (own, others) = if (parent.table === reading.nodes) nodeKeys to linkKeys else linkKeys to nodeKeys
                    val key = own[id]
                    if (id == null) reader.skipElement() else reader.value()?.let { value ->
                        // a key that is not declared, or not for this element, has the type of its values
                        val column = if (key != null) parent.table.column(key.name, key.type) else parent.table.column(parent.table.uniqueOf(others[id]?.name ?: id), Type.ANY)
                        column[parent.row] = value
                    }
                }
                reader.isNamed("node") -> start(reading.nodes, reading.node(requireNotNull(reader.attribute("id")) { "A node without an id, after ${reading.nodes.rows} nodes" }), parent.directed, nodeKeys)
                reader.isNamed("edge") -> {
                    val from = reader.attribute("source")
                    val to = reader.attribute("target")
                    require(from != null && to != null) { "An edge without a source or a target, after ${reading.links.rows} edges" }
                    val directed = when (reader.attribute("directed")) { "true" -> true; "false" -> false; else -> parent.directed }
                    start(reading.links, reading.link(from, to, directed), directed, linkKeys)
                }
                else -> reader.skipElement()
            }
        }
    }
    return reading.file()
}

/** The text of the child [name] of the current element, read to its end. */
internal fun XmlReader.childText(name: String): String? {
    val parent = depth - 1
    var text: String? = null
    while (depth > parent) when (next()) {
        XmlReader.START -> if (text == null && isNamed(name)) text = readText() else skipElement()
        XmlReader.EOF -> return text
    }
    return text
}

/** The text of the current element, read to its end: null if it has elements, as the graphics of yEd. */
private fun XmlReader.value(): String? {
    val parent = depth - 1
    val text = StringBuilder()
    var hasElements = false
    while (depth > parent) when (next()) {
        XmlReader.TEXT -> text.append(text())
        XmlReader.START -> { hasElements = true; skipElement() }
        XmlReader.EOF -> break
    }
    return if (hasElements) null else text.toString()
}

/**
 * The network as GraphML, for yEd, Gephi, NetworkX, igraph and others: the key of each node is its `id`, the other columns of the
 * nodes and of the links are attributes. Gephi takes the weight from a column that is called `weight`.
 *
 * Empty values are left out, and so are NaN and the infinite numbers, which not all tools read. Links without a node at one of
 * their ends are left out too.
 */
@ExperimentalGraphApi
fun <C> Network<C>.toGraphml(): String {
    val file = Written(this)
    return buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<graphml xmlns=\"http://graphml.graphdrawing.org/xmlns\">\n")
        for ((which, letter, attributes) in listOf(Triple("node", 'n', file.nodes), Triple("edge", 'e', file.links))) attributes.forEachIndexed { i, attribute ->
            append("  <key id=\"").append(letter).append(i).append("\" for=\"").append(which).append("\" attr.name=\"").appendXml(attribute.name)
            append("\" attr.type=\"").append(when (attribute.type) { Type.INT -> "int"; Type.LONG -> "long"; Type.DOUBLE -> "double"; Type.BOOLEAN -> "boolean"; else -> "string" }).append("\"/>\n")
        }
        append("  <graph edgedefault=\"").append(if (isDirected) "directed" else "undirected").append("\">\n")
        fun data(attributes: List<Attribute>, letter: Char, row: Int, element: String) {
            var isEmpty = true
            attributes.forEachIndexed { i, attribute ->
                val value = attribute.text(row) ?: return@forEachIndexed
                if (isEmpty) append(">\n")
                isEmpty = false
                append("      <data key=\"").append(letter).append(i).append("\">").appendXml(value).append("</data>\n")
            }
            if (isEmpty) append("/>\n") else append("    </").append(element).append(">\n")
        }
        for (row in file.keys.indices) {
            append("    <node id=\"").appendXml(file.keys[row]).append('"')
            data(file.nodes, 'n', row, "node")
        }
        file.forEachLink { row, from, to ->
            append("    <edge source=\"").appendXml(file.keys[from]).append("\" target=\"").appendXml(file.keys[to]).append('"')
            data(file.links, 'e', row, "edge")
        }
        append("  </graph>\n</graphml>\n")
    }
}
