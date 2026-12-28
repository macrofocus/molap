/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(InternalMolapApi::class)

package org.molap.graphfiles

import org.molap.dataframe.InternalMolapApi
import org.molap.graph.ExperimentalGraphApi
import org.molap.graphfiles.Written.Companion.named
import org.molap.network.Network
import org.molap.xml.XmlReader

/**
 * Reads a GEXF file, the format of Gephi (1.1 to 1.3). The label of the nodes and links is in a column `Label`, the weight in
 * `Weight`, the position of the nodes in `X` and `Y`, the kind of the links in `Kind`. If some links have a weight of their own, the others have 1,
 * as Gephi writes them. Nodes inside nodes are read into the same table. Of a network that changes in time, the last value of
 * each attribute is taken; colours, sizes and the ids of edges are left out.
 *
 * @throws IllegalArgumentException if the text is no GEXF
 */
@ExperimentalGraphApi
fun readGexf(text: String): GraphFile = gexf(text.encodeToByteArray())

/** Reads a GEXF file from its [bytes], in the encoding that it declares: see the other [readGexf]. */
@ExperimentalGraphApi
fun readGexf(bytes: ByteArray): GraphFile = gexf(xmlInUtf8(bytes))

private class Declared(val name: String, val title: String, val type: Type, val default: String?)

private fun Table.declare(attributes: Map<String, Declared>) {
    for (attribute in attributes.values) column(attribute.name, attribute.type)
}

@OptIn(ExperimentalGraphApi::class)
private fun gexf(bytes: ByteArray): GraphFile {
    val reading = Reading(listOf(GraphFile.LABEL, GraphFile.X, GraphFile.Y), listOf(GraphFile.WEIGHT, GraphFile.LABEL))
    val ofNodes = LinkedHashMap<String, Declared>()
    val ofLinks = LinkedHashMap<String, Declared>()
    // the attributes first, wherever they are
    val declarations = rootOf(bytes, "gexf", "GEXF")
    var hasGraph = false
    var map = ofNodes
    while (true) {
        val event = declarations.goesOn("GEXF")
        if (event == XmlReader.EOF) break
        if (event != XmlReader.START) continue
        when {
            declarations.isNamed("graph") -> hasGraph = true
            declarations.isNamed("attributes") -> map = if (declarations.attribute("class") == "edge") ofLinks else ofNodes
            declarations.isNamed("attribute") -> {
                val id = declarations.attribute("id")
                val name = declarations.attribute("title")?.takeIf { it.isNotBlank() } ?: id
                val type = when (declarations.attribute("type")) { "integer", "short", "byte" -> Type.INT; "long" -> Type.LONG; "float", "double" -> Type.DOUBLE; "boolean" -> Type.BOOLEAN; else -> Type.TEXT }
                val default = declarations.childText("default")
                if (id != null && name != null) map[id] = Declared((if (map === ofNodes) reading.nodes else reading.links).unique(name, map.values.map { it.name }), name, type, default)
            }
            else -> declarations.skipElement()
        }
    }
    require(hasGraph) { "No graph in the GEXF file" }

    val reader = rootOf(bytes, "gexf", "GEXF")
    val open = ArrayDeque<Open>()
    fun start(table: Table, row: Int, attributes: Map<String, Declared>) {
        reader.attribute("label")?.takeIf { table === reading.nodes || it.isNotEmpty() }?.let { table.column(GraphFile.LABEL, Type.TEXT)[row] = it }
        if (row == 0) table.declare(attributes)
        for (attribute in attributes.values) if (attribute.default != null) table.column(attribute.name, attribute.type)[row] = attribute.default
        open.addLast(Open(reader.depth, table, row, false))
    }
    while (true) when (reader.goesOn("GEXF")) {
        XmlReader.EOF -> break
        XmlReader.END -> if (open.lastOrNull()?.depth == reader.depth + 1) open.removeLast()
        XmlReader.START -> {
            val parent = open.lastOrNull()
            when {
                // the links have no direction unless the file says so
                reader.isNamed("graph") -> reading.directedByDefault = reader.attribute("defaultedgetype") == "directed"
                reader.isNamed("nodes") || reader.isNamed("edges") || reader.isNamed("attvalues") -> {}
                reader.isNamed("node") -> start(reading.nodes, reading.node(requireNotNull(reader.attribute("id")) { "A node without an id, after ${reading.nodes.rows} nodes" }), ofNodes)
                reader.isNamed("edge") -> {
                    val from = reader.attribute("source")
                    val to = reader.attribute("target")
                    require(from != null && to != null) { "An edge without a source or a target, after ${reading.links.rows} edges" }
                    val row = reading.link(from, to, when (reader.attribute("type")) { "directed" -> true; "undirected", "mutual" -> false; else -> null })
                    reader.attribute("weight")?.let { reading.links.column(GraphFile.WEIGHT, Type.DOUBLE)[row] = it }
                    start(reading.links, row, ofLinks)
                    reader.attribute("kind")?.let { reading.links.column(reading.links.uniqueOf("Kind"), Type.TEXT)[row] = it }
                }
                reader.isNamed("attvalue") -> if (parent?.table != null) {
                    // `id` in the first versions of the format
                    val id = reader.attribute("for") ?: reader.attribute("id")
                    val attribute = (if (parent.table === reading.nodes) ofNodes else ofLinks)[id]
                    // one that is not declared has the type of its values
                    val column = if (attribute != null) parent.table.column(attribute.name, attribute.type) else id?.let { parent.table.column(parent.table.uniqueOf(it), Type.ANY) }
                    reader.attribute("value")?.let { column?.set(parent.row, it) }
                }
                reader.isNamed("position") && parent?.table === reading.nodes -> for (name in listOf(GraphFile.X, GraphFile.Y)) {
                    reader.attribute(name.lowercase())?.let { reading.nodes.column(name, Type.DOUBLE)[parent.row] = it }
                }
                else -> reader.skipElement()
            }
        }
    }
    reading.nodes.declare(ofNodes)
    reading.links.declare(ofLinks)
    // Gephi leaves out a weight of 1, but not one that changes in time, which it writes as an attribute
    reading.links[GraphFile.WEIGHT]?.fill(reading.links.rows, "1")
    if (reading.links[GraphFile.WEIGHT] == null) {
        val weight = ofLinks.entries.firstOrNull { (id, it) -> it.type in Column.NUMBERS && (id == "weight" || it.title.equals(GraphFile.WEIGHT, ignoreCase = true)) }
        if (weight != null) reading.links.rename(weight.value.name, GraphFile.WEIGHT)
    }
    return reading.file()
}


/**
 * The network as GEXF 1.2, for Gephi and NetworkX: the key of each node is its `id`, the other columns are attributes. The
 * weight of the network is the weight of the links, read again as a column `Weight`, an empty one as 0, as the measures count it. The label of a node is its column `Label`,
 * or else its key; its position is that of its columns `X` and `Y`, if they are numbers.
 *
 * Empty values are left out, and so are NaN and the infinite numbers. Links without a node at one of their ends are left out too.
 */
@ExperimentalGraphApi
fun <C> Network<C>.toGexf(): String {
    val file = Written(this)
    val label = file.nodes.named(GraphFile.LABEL)
    val x = file.nodes.named(GraphFile.X, Type.INT, Type.LONG, Type.DOUBLE)
    val y = file.nodes.named(GraphFile.Y, Type.INT, Type.LONG, Type.DOUBLE)
    val isPlaced = x != null && y != null
    val linkLabel = file.linksWithoutWeight.named(GraphFile.LABEL)
    val nodes = file.nodes.filter { it !== label && !(isPlaced && (it === x || it === y)) }
    val links = file.linksWithoutWeight.filter { it !== linkLabel }
    return buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gexf xmlns=\"http://www.gexf.net/1.2draft\" xmlns:viz=\"http://www.gexf.net/1.2draft/viz\" version=\"1.2\">\n")
        append("  <graph mode=\"static\" defaultedgetype=\"").append(if (isDirected) "directed" else "undirected").append("\">\n")
        for ((which, attributes) in listOf("node" to nodes, "edge" to links)) if (attributes.isNotEmpty()) {
            append("    <attributes class=\"").append(which).append("\" mode=\"static\">\n")
            attributes.forEachIndexed { i, attribute ->
                append("      <attribute id=\"").append(i).append("\" title=\"").appendXml(attribute.name).append("\" type=\"")
                append(when (attribute.type) { Type.INT -> "integer"; Type.LONG -> "long"; Type.DOUBLE -> "double"; Type.BOOLEAN -> "boolean"; else -> "string" }).append("\"/>\n")
            }
            append("    </attributes>\n")
        }
        fun values(attributes: List<Attribute>, row: Int) {
            if (attributes.none { it.text(row) != null }) return
            append("        <attvalues>\n")
            attributes.forEachIndexed { i, attribute -> attribute.text(row)?.let { append("          <attvalue for=\"").append(i).append("\" value=\"").appendXml(it).append("\"/>\n") } }
            append("        </attvalues>\n")
        }
        append("    <nodes>\n")
        for (row in file.keys.indices) {
            append("      <node id=\"").appendXml(file.keys[row]).append("\" label=\"").appendXml(label?.text(row) ?: file.keys[row]).append("\">\n")
            values(nodes, row)
            val left = x?.text(row)
            val top = y?.text(row)
            if (isPlaced && (left != null || top != null)) {
                append("        <viz:position")
                left?.let { append(" x=\"").append(it).append('"') }
                top?.let { append(" y=\"").append(it).append('"') }
                append(" z=\"0.0\"/>\n")
            }
            append("      </node>\n")
        }
        append("    </nodes>\n    <edges>\n")
        file.forEachLink { row, from, to ->
            append("      <edge id=\"").append(row).append("\" source=\"").appendXml(file.keys[from]).append("\" target=\"").appendXml(file.keys[to]).append('"')
            linkLabel?.text(row)?.let { append(" label=\"").appendXml(it).append('"') }
            if (file.weight != null) append(" weight=\"").append(file.weight.text(row) ?: "0.0").append('"')
            append(">\n")
            values(links, row)
            append("      </edge>\n")
        }
        append("    </edges>\n  </graph>\n</gexf>\n")
    }
}
