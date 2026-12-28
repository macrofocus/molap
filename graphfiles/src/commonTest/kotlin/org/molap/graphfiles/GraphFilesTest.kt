/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.graphfiles

import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.graph.ExperimentalGraphApi
import org.molap.graph.IntegrityException
import org.molap.network.MissingNodes
import org.molap.network.Network
import org.molap.network.networkOf

/** The samples of other tools were written by NetworkX 3.7 and igraph 1.0, the rest by hand after their descriptions. */
class GraphFilesTest {
    private fun DataFrame<Int, String, Any?>.values(column: String): List<Any?> = rows().map { getValueAt(it, column) }
    private fun DataFrame<Int, String, Any?>.types(): List<Pair<String, KClass<*>>> = columns().map { it to getColumnClass(it) }

    private val nodes = columnStoreOf(
        "code" to dataColumnOf("zrh", "gva", "a \"b\" <c> & d", "東京 😀", "alone"),
        "Label" to dataColumnOf("Zürich", "Genève", null, "Tokyo", "x"),
        "people" to dataColumnOf(Int::class, listOf(421878, 203856, null, 14000000, -1)),
        "big" to dataColumnOf(Long::class, listOf(12345678901L, 1L, null, 2L, 3L)),
        "share" to dataColumnOf(Double::class, listOf(0.5, 1e21, Double.NaN, 1e-7, Double.POSITIVE_INFINITY)),
        "capital" to dataColumnOf(Boolean::class, listOf(false, true, null, true, false)),
        "X" to dataColumnOf(8.5, 6.25, 1.0, 139.5, 0.0), "Y" to dataColumnOf(47.5, 46.25, 2.0, 35.5, 0.0),
        "a note, long" to dataColumnOf("1", "2\nlines", " y ", "tab\tx", null),
    )
    private val links = columnStoreOf(
        "from" to dataColumnOf("zrh", "zrh", "a \"b\" <c> & d", "東京 😀", "gva", null),
        "to" to dataColumnOf("gva", "gva", "東京 😀", "zrh", "gva", "zrh"),
        "km" to dataColumnOf(Double::class, listOf(230.0, 231.5, null, 9600.0, 0.0, 1.0)),
        "kind" to dataColumnOf("rail", "road, \"A1\"", "x & y", null, "loop", "none"),
    )

    private fun network(directed: Boolean): Network<String> = networkOf(nodes, "code", links, "from", "to", "km", directed)

    private val keys = nodes.values("code")
    private val shares = listOf<Any?>(0.5, 1e21, null, 1e-7, null)

    /** What is written is read again: the same nodes, links, types and values, but for what the format has no place for. */
    @Test
    fun graphmlAgain() {
        for (directed in listOf(true, false)) {
            val file = readGraphml(network(directed).toGraphml())
            assertEquals(directed, file.isDirected)
            assertEquals(null, file.weight)
            assertEquals(listOf("Id" to String::class, "Label" to String::class, "people" to Int::class, "big" to Long::class, "share" to Double::class, "capital" to Boolean::class, "X" to Double::class, "Y" to Double::class, "a note, long" to String::class), file.nodes.types())
            assertEquals(keys, file.nodes.values("Id"))
            assertEquals(shares, file.nodes.values("share"))
            for (name in listOf("Label", "people", "big", "capital", "X", "Y", "a note, long")) assertEquals(nodes.values(name), file.nodes.values(name), name)
            assertEquals(listOf("Source" to String::class, "Target" to String::class, "km" to Double::class, "kind" to String::class), file.links.types())
            for ((name, own) in listOf("Source" to "from", "Target" to "to", "km" to "km", "kind" to "kind")) assertEquals(links.values(own).take(5), file.links.values(name), name)
            val again = file.network(weight = "km")
            assertEquals(5, again.graph.nodeCount)
            assertEquals(5, again.graph.linkCount)
            assertEquals(network(directed).toGraphml(), networkOf(file.nodes, "Id", file.links, "Source", "Target", "km", directed).toGraphml())
        }
    }

    @Test
    fun gexfAgain() {
        for (directed in listOf(true, false)) {
            val file = readGexf(network(directed).toGexf())
            assertEquals(directed, file.isDirected)
            assertEquals("Weight", file.weight)
            assertEquals(keys, file.nodes.values("Id"))
            // the key where there is no label
            assertEquals(listOf<Any?>("Zürich", "Genève", "a \"b\" <c> & d", "Tokyo", "x"), file.nodes.values("Label"))
            assertEquals(shares, file.nodes.values("share"))
            for (name in listOf("people", "big", "capital", "X", "Y", "a note, long")) {
                assertEquals(nodes.values(name), file.nodes.values(name), name)
                assertEquals(nodes.getColumnClass(name), file.nodes.getColumnClass(name), name)
            }
            assertEquals(listOf<Any?>(230.0, 231.5, 0.0, 9600.0, 0.0), file.links.values("Weight"))
            assertEquals(links.values("kind").take(5), file.links.values("kind"))
        }
    }

    @Test
    fun gmlAgain() {
        for (directed in listOf(true, false)) {
            val text = network(directed).toGml()
            assertTrue(text.all { it in ' '..'~' || it == '\n' || it == '\t' }, "only ASCII")
            assertTrue("multigraph 1" in text)
            val file = readGml(text)
            assertEquals(directed, file.isDirected)
            assertEquals("weight", file.weight)
            assertEquals(listOf<Any?>(0, 1, 2, 3, 4), file.nodes.values("Id"))
            assertEquals(keys, file.nodes.values("Label"))
            assertEquals(nodes.values("Label"), file.nodes.values("Label 2"))
            assertEquals(shares, file.nodes.values("share"))
            assertEquals(nodes.values("people"), file.nodes.values("people"))
            assertEquals(listOf<Any?>("12345678901", "1", null, "2", "3"), file.nodes.values("big"))
            assertEquals(listOf<Any?>(0, 1, null, 1, 0), file.nodes.values("capital"))
            assertEquals(nodes.values("X"), file.nodes.values("X"))
            assertEquals(nodes.values("a note, long"), file.nodes.values("a_note__long"))
            assertEquals(listOf<Any?>(0, 0, 2, 3, 1), file.links.values("Source"))
            assertEquals(listOf<Any?>(1, 1, 3, 0, 1), file.links.values("Target"))
            assertEquals(links.values("km").take(5), file.links.values("weight"))
            assertEquals(links.values("kind").take(5), file.links.values("kind"))
        }
        // whole numbers stay the keys, and names that the format does not allow become others
        val numbered = networkOf(columnStoreOf("n" to dataColumnOf(7, 3), "id" to dataColumnOf("a", "b"), "1st %" to dataColumnOf(1.0, 2.0), "1st $" to dataColumnOf(1e300, -5.0)), "n", columnStoreOf("a" to dataColumnOf(7), "b" to dataColumnOf(3)), "a", "b").toGml()
        assertTrue("multigraph" !in numbered)
        val file = readGml(numbered)
        assertEquals(listOf("Id", "Label", "id2", "a1st__", "a1st__2"), file.nodes.columns().toList())
        assertEquals(listOf<Any?>(7, 3), file.nodes.values("Id"))
        assertEquals(listOf<Any?>(1e300, -5.0), file.nodes.values("a1st__2"))
    }

    @Test
    fun pajekAgain() {
        for (directed in listOf(true, false)) {
            val file = readPajek(network(directed).toPajek())
            assertEquals(directed, file.isDirected)
            assertEquals(listOf<Any?>(1, 2, 3, 4, 5), file.nodes.values("Id"))
            assertEquals(listOf<Any?>("zrh", "gva", "a 'b' <c> & d", "東京 😀", "alone"), file.nodes.values("Label"))
            assertEquals(listOf<Any?>(1, 1, 3, 4, 2), file.links.values("Source"))
            assertEquals(listOf<Any?>(230.0, 231.5, 0.0, 9600.0, 0.0), file.links.values("Weight"))
        }
    }

    /** Groups, default values, graphics, a key after the graph, an edge with a direction of its own. */
    @Test
    fun graphmlOfOthers() {
        val file = readGraphml("""<?xml version="1.0"?>
            <!DOCTYPE graphml SYSTEM "http://www.graphdrawing.org/dtds/graphml.dtd"><!-- as yEd -->
            <g:graphml xmlns:g="http://graphml.graphdrawing.org/xmlns" xmlns:y="http://www.yworks.com/xml/graphml">
            <g:key id="d0" for="node" attr.name="colour" attr.type="string"><g:default>yellow</g:default></g:key>
            <g:key id="d1" for="node" yfiles.type="nodegraphics"/><g:key id="d2" for="node" attr.name="id" attr.type="int"/>
            <g:graph edgedefault="undirected"><g:desc>none</g:desc>
              <g:node id="n0"><g:data key="d1"><y:ShapeNode><y:Fill color="#FFCC00"/>text</y:ShapeNode></g:data>
                <g:graph edgedefault="directed"><g:node id="n0::0"><g:data key="d2">12345678901</g:data></g:node><g:node id="n0::1"/><g:edge source="n0::0" target="n0::1"/></g:graph>
                <g:data key="d0">green</g:data><g:port name="p"/></g:node>
              <g:edge source="n0" target="n0::1"><g:data key="late"><![CDATA[a < b]]></g:data></g:edge>
              <g:hyperedge><g:endpoint node="n0"/></g:hyperedge>
              <g:edge source="n0" target="n0"/>
            </g:graph><g:key id="late" for="edge" attr.name="source"/></g:graphml>""")
        assertEquals(listOf<Any?>("n0", "n0::0", "n0::1"), file.nodes.values("Id"))
        assertEquals(listOf<Any?>("green", "yellow", "yellow"), file.nodes.values("colour"))
        // no graphics, a taken name, and a number too large for the type given
        assertEquals(listOf<Any?>(null, null, null), file.nodes.values("d1"))
        assertEquals(listOf<Any?>(null, 12345678901L, null), file.nodes.values("id 2"))
        assertEquals(listOf<Any?>(null, "a < b", null), file.links.values("source 2"))
        // some links have a direction: the others are in the network both ways, but for that from a node to itself
        assertTrue(file.isDirected)
        assertEquals(listOf<Any?>(true, false, false), file.links.values("Directed"))
        val network = file.network()
        assertEquals(listOf<Any?>("n0::0", "n0", "n0", "n0::1"), (0 until 4).map { network.links.dataFrameValue(it, "Source") })
        assertEquals(4, network.graph.linkCount)
    }

    @Suppress("UNCHECKED_CAST")
    private fun DataFrame<*, String, *>.dataFrameValue(row: Int, column: String): Any? = (this as DataFrame<Int, String, Any?>).getValueAt(row, column)

    @Test
    fun gexfOfOthers() {
        val file = readGexf("""<gexf xmlns="http://www.gexf.net/1.3" xmlns:viz="http://www.gexf.net/1.3/viz" version="1.3"><meta><creator>Gephi</creator></meta>
            <graph defaultedgetype="undirected" mode="dynamic">
            <attributes class="node" mode="dynamic"><attribute id="modularity" title="Modularity Class" type="integer"><default>0</default></attribute><attribute id="1" title="label" type="float"/></attributes>
            <attributes class="edge"><attribute id="1" title="weight" type="string"/></attributes>
            <nodes count="3"><node id="1" label="one"><attvalues><attvalue for="modularity" value="4" start="1"/><attvalue for="modularity" value="5" start="2"/><attvalue id="1" value="INF"/></attvalues>
                <viz:size value="3"/><viz:position x="-1.5" y="2" z="0"/><nodes><node id="2"/></nodes></node><node id="3" label=""/></nodes>
            <edges><edge id="0" source="1" target="2" weight="2.5"/><edge id="1" source="2" target="3" type="mutual" label="x"><attvalues><attvalue for="1" value="heavy"/></attvalues></edge></edges></graph></gexf>""")
        assertEquals(false, file.isDirected)
        assertEquals(listOf<Any?>("one", null, ""), file.nodes.values("Label"))
        assertEquals(listOf<Any?>(5, 0, 0), file.nodes.values("Modularity Class"))
        assertEquals(listOf<Any?>(Double.POSITIVE_INFINITY, null, null), file.nodes.values("label 2"))
        assertEquals(listOf<Any?>(-1.5, null, null), file.nodes.values("X"))
        assertEquals(listOf<Any?>(2.5, 1.0), file.links.values("Weight"))
        assertEquals(listOf<Any?>(null, "heavy"), file.links.values("weight 2"))
        assertEquals(listOf("Source", "Target", "Weight", "weight 2", "Label"), file.links.columns().toList())
        assertEquals("Weight", file.weight)
        assertEquals(2, file.network().graph.linkCount)
    }

    @Test
    fun pajekOfOthers() {
        val file = readPajek("\uFEFF%  a comment\r\n*Network friends\r\n*Vertices 4\r\n1 \"Ann Lee\" 0.1 0.2 0.5 box ic Red x_fact 2\r\n3 Carl 0.3 0.4 ic \"12\"\r\n\r\n" +
            "*Arcs :1 \"likes\"\r\n1 2 -1.5 c Blue\r\n2 3 [1-5]\r\n*Edges\r\n3 4 2 [1]\r\n*Arcslist\r\n4 1 2\r\n*Edgeslist\r\n1 3\r\n*Partition sizes\r\n*Vertices 4\r\n1\r\n")
        assertEquals(listOf<Any?>(1, 2, 3, 4), file.nodes.values("Id"))
        assertEquals(listOf<Any?>("Ann Lee", null, "Carl", null), file.nodes.values("Label"))
        assertEquals(listOf<Any?>(0.5, null, null, null), file.nodes.values("Z"))
        assertEquals(listOf<Any?>("box", null, null, null), file.nodes.values("Shape"))
        assertEquals(listOf<Any?>("Red", null, "12", null), file.nodes.values("ic"))
        assertEquals(listOf<Any?>(2, null, null, null), file.nodes.values("x_fact"))
        assertEquals(listOf<Any?>(1, 2, 3, 4, 4, 1), file.links.values("Source"))
        assertEquals(listOf<Any?>(2, 3, 4, 1, 2, 3), file.links.values("Target"))
        assertEquals(listOf<Any?>(-1.5, 1.0, 2.0, 1.0, 1.0, 1.0), file.links.values("Weight"))
        assertEquals(listOf<Any?>("likes", "likes", null, null, null, null), file.links.values("Relation"))
        assertEquals(listOf<Any?>(true, true, false, true, true, false), file.links.values("Directed"))
        assertEquals(8, file.network(weight = null).graph.linkCount)

        val matrix = readPajek("*vertices 3\n*matrix\n0 1 0\n0 0 2.5\n1 0 0\n")
        assertEquals(listOf<Any?>(1 to 2, 2 to 3, 3 to 1), matrix.links.values("Source").zip(matrix.links.values("Target")))
        assertTrue(matrix.isDirected)
        val twoKinds = readPajek("*Vertices 5 2\n*Matrix\n1 0 1\n0 3 0\n")
        assertEquals(listOf<Any?>(1 to 3, 1 to 5, 2 to 4), twoKinds.links.values("Source").zip(twoKinds.links.values("Target")))
        assertEquals(false, twoKinds.isDirected)
    }

    @Test
    fun gmlOfOthers() {
        val file = readGml("""# a comment [ "
            Creator "igraph version 1.0.0"
            Version 1
            graph [ comment "x ] y" directed 1
              node [ id 5 label "Z&#252;rich &amp; &#x1F600;" value 3 graphics [ x 1.5 y -2 w 30 type "box" ] LabelGraphics [ text "t" ] ]
              node [ label "no" id 12345678901 value 2.5 ]
              edge [ target 5 source 12345678901 value 1E+2 id "7" ]
            ]
            graph [ node [ id 9 ] ]""")
        assertTrue(file.isDirected)
        assertEquals(listOf<Any?>(5L, 12345678901L), file.nodes.values("Id"))
        assertEquals(listOf<Any?>("Zürich & 😀", "no"), file.nodes.values("Label"))
        assertEquals(listOf<Any?>(3.0, 2.5), file.nodes.values("value"))
        assertEquals(listOf<Any?>(1.5, null), file.nodes.values("X"))
        assertEquals(listOf<Any?>(100.0), file.links.values("value"))
        assertEquals(listOf<Any?>("7"), file.links.values("id"))
        assertEquals("value", file.weight)
        assertEquals(1, file.network().graph.linkCount)
        assertEquals(listOf<Any?>("a", "2"), readGml("graph [ node [ id \"a\" ] node [ id 2 ] edge [ source 2 target \"a\" ] ]").nodes.values("Id"))
    }

    /** What other tools write in a way of their own: wrong weights without an error if it were not known. */
    @Test
    fun weightsOfOthers() {
        // NetworkX: a key for the whole numbers of an attribute, another for the decimal ones
        val split = readGraphml("""<graphml><key id="d1" for="edge" attr.name="weight" attr.type="double"/><key id="d0" for="edge" attr.name="weight" attr.type="long"/>
            <key id="d2" for="node" attr.name="v" attr.type="int"/><key id="d3" for="node" attr.name="v" attr.type="string"/>
            <graph edgedefault="undirected"><node id="a"><data key="d2">1</data></node><node id="b"><data key="d3">x</data></node>
            <edge source="a" target="b"><data key="d0">3</data></edge><edge source="b" target="b"><data key="d1">0.5</data></edge></graph></graphml>""")
        assertEquals(listOf<Any?>(3.0, 0.5), split.links.values("weight"))
        assertEquals(listOf("Source", "Target", "weight"), split.links.columns().toList())
        assertEquals(listOf<Any?>("1", "x"), split.nodes.values("v"))
        // Gephi: a weight that changes in time, where a missing one is 0; a missing one that does not is 1, see gexfOfOthers
        val moving = readGexf("""<gexf><graph><attributes class="edge" mode="dynamic"><attribute id="w" title="kind" type="string"/><attribute id="weight" title="Weight" type="double"/></attributes>
            <nodes><node id="a"/><node id="b"/></nodes><edges><edge source="a" target="b" kind="rail"><attvalues><attvalue for="weight" value="5"/><attvalue for="weight" value="7"/></attvalues></edge><edge source="a" target="b"/></edges></graph></gexf>""")
        assertEquals("Weight", moving.weight)
        assertEquals(listOf<Any?>(7.0, null), moving.links.values("Weight"))
        assertEquals(listOf<Any?>("rail", null), moving.links.values("Kind 2"))
        assertEquals(listOf<Any?>(null, null), moving.links.values("kind"))
        // an attribute, whose empty cells are not 1
        val own = networkOf(columnStoreOf("k" to dataColumnOf("a", "b")), "k", columnStoreOf("a" to dataColumnOf("a", "b"), "b" to dataColumnOf("b", "a"), "weight" to dataColumnOf(Double::class, listOf(null, 5.0))), "a", "b")
        assertEquals(listOf<Any?>(null, 5.0), readGexf(own.toGexf()).links.values("Weight"))
        // whole numbers that GML has no place for
        assertEquals(listOf<Any?>(3_000_000_000L, 5L), readGml("graph [ node [ id 1 ] edge [ source 1 target 1 weight \"3000000000\" ] edge [ source 1 target 1 weight 5 ] ]").links.values("weight"))
        val bytes = networkOf(columnStoreOf("k" to dataColumnOf("a", "b")), "k", columnStoreOf("a" to dataColumnOf("a", "b"), "b" to dataColumnOf("b", "a"), "bytes" to dataColumnOf(3_000_000_000L, 5L)), "a", "b", "bytes")
        assertEquals(listOf<Any?>(3e9, 5.0), readGml(bytes.toGml()).let { it.links.values(it.weight!!) })
    }

    /** Values that the file does not declare, half a position, columns without a value. */
    @Test
    fun nothingIsLost() {
        val file = readGraphml("""<graphml><key id="n" for="node" attr.name="v" attr.type="int"/><graph><node id="a" xml:id="p"><data key="n">4</data><data key="k">1</data></node><node id="b"/>
            <edge source="a" target="b"><data key="n">&#x0001F600;</data></edge></graph></graphml>""")
        assertEquals(listOf<Any?>("a", "b"), file.nodes.values("Id"))
        assertEquals(listOf<Any?>(1, null), file.nodes.values("k"))
        assertEquals(listOf<Any?>("😀"), file.links.values("v"))
        assertEquals(listOf<Any?>(1, 2), readGexf("""<gexf><graph><nodes><node id="a"><attvalues><attvalue for="v" value="1"/></attvalues></node><node id="b"><attvalues><attvalue for="v" value="2"/></attvalues></node></nodes></graph></gexf>""").nodes.values("v"))
        val half = networkOf(columnStoreOf("k" to dataColumnOf("a", "b", "c"), "none" to dataColumnOf(Double::class, listOf(null, Double.NaN, null)), "X" to dataColumnOf(Double::class, listOf(5.5, null, null)), "Y" to dataColumnOf(Double::class, listOf(null, 8.5, Double.NaN))), "k",
            columnStoreOf("a" to dataColumnOf("a", "a"), "b" to dataColumnOf("b", "b"), "key" to dataColumnOf("x", "x")), "a", "b")
        for (read in listOf(readGexf(half.toGexf()), readGml(half.toGml()))) {
            assertEquals(listOf<Any?>(5.5, null, null), read.nodes.values("X"))
            assertEquals(listOf<Any?>(null, 8.5, null), read.nodes.values("Y"))
        }
        assertEquals("none" to Double::class, readGexf(half.toGexf()).nodes.types()[2])
        // NetworkX takes `key` for its own
        assertTrue("key2 \"x\"" in half.toGml())
        for (text in listOf("\nabc", "a\n\nb", "a\n \n\nb", "t\n")) {
            val gml = networkOf(columnStoreOf("k" to dataColumnOf(text)), "k", columnStoreOf("a" to dataColumnOf<String>(), "b" to dataColumnOf<String>()), "a", "b").toGml()
            assertTrue(gml.trimEnd().lines().none { it.isBlank() || it.trim() == "label \"" }, gml)
            assertEquals(listOf<Any?>(text), readGml(gml).nodes.values("Label"))
        }
        // keys that are texts are not numbers
        assertEquals(listOf<Any?>("01", "1", ""), readGml("graph [ node [ id \"01\" ] node [ id \"1\" ] node [ id \"\" ] edge [ source \"01\" target \"1\" ] ]").nodes.values("Id"))
        assertEquals(listOf<Any?>(1, 2), readGml("graph [ node [ id \"1\" ] node [ id 2 ] ]").nodes.values("Id"))
    }

    @Test
    fun notationsOfPajek() {
        // as NetworkX and igraph write quotes and backslashes, and as most write a backslash
        val names = readPajek("*vertices 5\n1 \"a \\\"q\\\" b\" 0.0 1.5 box note \"x \\\\ y\"\n2 \"C:\\dir\"\n3 \"back\\\"\n4 \"&#34;q&#34;\"\n5 \"C:\\\\dir\"\n").nodes
        assertEquals(listOf<Any?>("a \"q\" b", "C:\\dir", "back\\", "\"q\"", "C:\\dir"), names.values("Label"))
        assertEquals("box", names.values("Shape")[0])
        assertEquals("x \\ y", names.values("note")[0])
        assertEquals(listOf<Any?>("\\\\server", "a \\\\ b", "C:\\"), readPajek("*Vertices 3\n1 \"\\\\server\"\n2 \"a \\\\ b\"\n3 \"C:\\\" 0.1 0.2 box note \" x\"\n").nodes.values("Label"))
        val links = readPajek("*Partition p\n*Vertices 2\n1\n0\n*Vector v\n*Vertices 2\n0.5\n1\n*Network n\n*Vertices 2\n1 a\n2 b\n*Arcs:1 \"asks\"\n1 2\n*Arcs\n2: 2 1 3\n*Partition q\n*Vertices 2\n1\n1\n")
        assertEquals(listOf<Any?>("a", "b"), links.nodes.values("Label"))
        assertEquals(listOf<Any?>("asks", "2"), links.links.values("Relation"))
        assertEquals(listOf<Any?>(1.0, 3.0), links.links.values("Weight"))
    }

    @Test
    fun encodings() {
        val text = "<?xml version=\"1.0\" encoding=\"ENC\"?><graphml><graph edgedefault=\"directed\"><node id=\"Zürich\"/></graph></graphml>"
        fun key(bytes: ByteArray) = readGraphml(bytes).nodes.values("Id").single()
        val latin = text.replace("ENC", "ISO-8859-1")
        assertEquals("Zürich", key(ByteArray(latin.length) { latin[it].code.toByte() }))
        val wide = "\uFEFF" + text.replace("ENC", "UTF-16")
        assertEquals("Zürich", key(ByteArray(wide.length * 2) { (if (it % 2 == 0) wide[it / 2].code else wide[it / 2].code shr 8).toByte() }))
        assertEquals("Zürich", key(ByteArray(wide.length * 2) { (if (it % 2 == 1) wide[it / 2].code else wide[it / 2].code shr 8).toByte() }))
        assertEquals("Zürich", key(("\uFEFF" + text.replace("ENC", "utf-8")).encodeToByteArray()))
        // a text is read as it is, whatever it says
        assertEquals("Zürich", readGraphml(latin).nodes.values("Id").single())
        assertTrue("KOI8-R" in assertFailsWith<IllegalArgumentException> { key(text.replace("ENC", "KOI8-R").encodeToByteArray()) }.message!!)
        val pajek = "*Vertices 1\n1 \"Zürich €\"\n"
        assertEquals(listOf<Any?>("Zürich €"), readPajek(pajek.encodeToByteArray()).nodes.values("Label"))
        assertEquals(listOf<Any?>("Zürich €"), readPajek(ByteArray(pajek.length) { if (pajek[it] == '€') 0x80.toByte() else pajek[it].code.toByte() }).nodes.values("Label"))
    }

    /** What cannot be in a file, and files that are none. */
    @Test
    fun whatIsRefused() {
        fun message(read: () -> Any): String = assertFailsWith<IllegalArgumentException> { read() }.message!!
        assertTrue("<gexf>" in message { readGraphml("<gexf/>") })
        assertTrue("no element" in message { readGraphml("") })
        assertTrue("ends too early" in message { readGraphml("<graphml><graph><node id=\"1\"") })
        assertTrue("ends too early" in message { readGexf("<gexf><graph>") })
        assertTrue("No graph" in message { readGexf("<gexf></gexf>") })
        // not well-formed: a table with something missing would be worse
        fun body(text: String) = message { readGraphml("<graphml>\n<key id=\"w\" for=\"node\"/><graph>$text</graph></graphml>") }
        assertTrue("line 2" in body("<node id=\"b\"/><node id=\"c/><node id=\"d\"/>"))
        assertTrue("not in quotes" in body("<node id=11/>"))
        assertTrue("has no value" in body("<node id/>"))
        assertTrue("edgesource" in body("<edgesource=\"a\" target=\"b\"/>"))
        assertTrue("no name" in body("<edge source=\"a\" target=\"b\" =\"5\"/>"))
        assertTrue("twice" in body("<edge source=\"a\" target=\"b\" source=\"b\"/>"))
        assertTrue("</edge>" in body("<node id=\"a\"></edge>"))
        assertTrue("follows the end" in message { readGraphml("<graphml/><graphml/>") })
        assertTrue("UTF-8" in message { readGraphml("<graphml><graph/></graphml>".encodeToByteArray() + 0xE4.toByte()) })
        assertTrue("without an id, after 1 nodes" in message { readGraphml("<graphml><graph><node id=\"1\"/><node/></graph></graphml>") })
        assertTrue("source or a target" in message { readGraphml("<graphml><graph><edge source=\"1\"/></graph></graphml>") })
        assertTrue("no *Vertices" in message { readPajek("1 2\n") })
        assertTrue("Line 3" in message { readPajek("*Vertices 2\n*Arcs\n1 3\n") })
        assertTrue("Line 1" in message { readPajek("*Arcs\n1 3\n") })
        assertTrue("no graph" in message { readGml("Creator \"x\"") })
        assertTrue("Line 2" in message { readGml("graph [\n node [ label \"x\" ] ]") })
        assertTrue("not closed" in message { readGml("graph [ node [ id 1 ]") })
        assertTrue("closing quote" in message { readGml("graph [ node [ id 1 label \"x ] ]") })
        // two nodes that are the same as texts
        assertTrue("Two nodes" in message { networkOf(columnStoreOf("k" to dataColumnOf<Any>(1, "1")), "k", columnStoreOf("a" to dataColumnOf<Any>(1), "b" to dataColumnOf<Any>("1")), "a", "b").toGraphml() })
        // a link to a node that the file does not have
        val file = readGraphml("<graphml><graph><node id=\"1\"/><edge source=\"1\" target=\"2\"/></graph></graphml>")
        assertFailsWith<IntegrityException> { file.network() }
        assertEquals(2, file.network(missing = MissingNodes.ADD).graph.nodeCount)
    }

    /** Controls and halves of characters, which XML does not allow, and an empty network. */
    @Test
    fun atTheEdges() {
        val odd = networkOf(columnStoreOf("k" to dataColumnOf("a\u0001", "b\uD800", "c\r\nd")), "k", columnStoreOf("a" to dataColumnOf("a\u0001"), "b" to dataColumnOf("c\r\nd")), "a", "b")
        for (file in listOf(readGraphml(odd.toGraphml()), readGexf(odd.toGexf()))) {
            assertEquals(listOf<Any?>("a\uFFFD", "b\uFFFD", "c\r\nd"), file.nodes.values("Id"))
            assertEquals(1, file.network().graph.linkCount)
        }
        val none = networkOf(columnStoreOf("k" to dataColumnOf<String>()), "k", columnStoreOf("a" to dataColumnOf<String>(), "b" to dataColumnOf<String>()), "a", "b", directed = false)
        for (file in listOf(readGraphml(none.toGraphml()), readGexf(none.toGexf()), readGml(none.toGml()), readPajek(none.toPajek()))) {
            assertEquals(0, file.nodes.rowCount)
            assertEquals(false, file.isDirected)
            assertEquals(0, file.network().graph.linkCount)
        }
    }

    /** Neither recursion nor a time that grows with the square. */
    @Test
    fun largeFiles() {
        val n = 20_000
        val large = networkOf(columnStoreOf("k" to dataColumnOf(Int::class, (0 until n).toList()), "v" to dataColumnOf(Double::class, List(n) { it / 8.0 })), "k",
            columnStoreOf("a" to dataColumnOf(Int::class, List(n) { it }), "b" to dataColumnOf(Int::class, List(n) { it * 7 % n })), "a", "b")
        assertEquals((n - 1) / 8.0, readGraphml(large.toGraphml()).nodes.getValueAt(n - 1, "v"))
        assertEquals(n, readGexf(large.toGexf()).network().graph.linkCount)
        assertEquals(n, readGml(large.toGml()).network().graph.linkCount)
        assertEquals(n, readPajek(large.toPajek()).network().graph.linkCount)
        val deep = readGraphml("<graphml>" + "<graph><node id=\"x\">".repeat(n) + "</node></graph>".repeat(n) + "</graphml>")
        assertEquals(n, deep.nodes.rowCount)
        assertEquals(1, readGml("graph [ node [ id 1 " + "a [ ".repeat(n) + "] ".repeat(n) + "] ]").nodes.rowCount)
    }
}
