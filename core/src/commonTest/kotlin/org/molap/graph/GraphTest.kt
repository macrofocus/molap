/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.graph

import org.molap.dataframe.DataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.WrappedDataFrame
import org.molap.dataframe.columnSlice
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.dataFrameOf
import org.molap.dataframe.filter
import org.molap.dataframe.rename
import org.molap.dataframe.sortBy
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GraphTest {
    private fun links(vararg links: Pair<Any?, Any?>) = dataFrameOf("from", "to")(*links.flatMap { listOf(it.first, it.second) }.toTypedArray())

    private fun Graph.linksOf(key: Any?, direction: Direction) = buildList { forEachLink(nodeOf(key), direction) { link, other -> add(link to keyOf(other)) } }

    @Test
    fun theNodesAreThoseThatOccur() {
        val graph = links("a" to "b", "c" to "a", "b" to "d", null to "a", "e" to null).graph("from", "to")
        // the column from first, then to; e has no link but occurs
        assertEquals(listOf<Any?>("a", "c", "b", "e", "d"), (0 until graph.nodeCount).map { graph.keyOf(it) })
        assertEquals(5, graph.linkRows)
        assertEquals(3, graph.linkCount)
        assertEquals(listOf(0, 1, 2, -1, -1), (0 until 5).map { graph.from(it) })
        assertEquals(listOf(2, 0, 4, -1, -1), (0 until 5).map { graph.to(it) })
        assertEquals(2, graph.nodeOf("b"))
        assertEquals(-1, graph.nodeOf("z"))
        assertEquals(-1, graph.nodeOf(null))
    }

    @Test
    fun theLinksOfANodeByDirection() {
        val table = links("a" to "b", "b" to "a", "a" to "a", "a" to "b", "c" to "a")
        val graph = table.graph("from", "to")
        assertEquals(listOf<Pair<Int, Any?>>(0 to "b", 2 to "a", 3 to "b"), graph.linksOf("a", Direction.OUT))
        assertEquals(listOf<Pair<Int, Any?>>(1 to "b", 2 to "a", 4 to "c"), graph.linksOf("a", Direction.IN))
        assertEquals(listOf<Pair<Int, Any?>>(0 to "b", 2 to "a", 3 to "b", 1 to "b", 4 to "c"), graph.linksOf("a", Direction.BOTH))
        assertEquals(listOf("c", "b"), graph.neighbors(graph.nodeOf("a")).map { graph.keyOf(it) }.sortedByDescending { it.toString() })
        assertContentEquals(intArrayOf(2, 1, 1), graph.degrees(Direction.OUT))
        assertContentEquals(intArrayOf(2, 2, 0), graph.degrees(Direction.IN))
        assertContentEquals(intArrayOf(4, 3, 1), graph.degrees())
        // without directions, whichever is asked for
        val undirected = table.graph("from", "to", directed = false)
        for (direction in Direction.entries) {
            assertContentEquals(intArrayOf(4, 3, 1), undirected.degrees(direction))
            assertEquals(5, undirected.linksOf("a", direction).size)
        }
        assertFailsWith<IllegalArgumentException> { graph.neighbors(3) }
        assertFailsWith<IllegalArgumentException> { graph.neighbors(-1) }
    }

    /** 2 as an Int, a Long, a Short or a Double is one node, 2.5 another. */
    @Test
    fun aWholeNumberIsOneNodeWhateverItsClass() {
        val table = columnStoreOf(
            "from" to dataColumnOf(Int::class, listOf(1, 2, 3)),
            "to" to dataColumnOf(Long::class, listOf(2L, 3L, 1L)),
        )
        val graph = table.graph("from", "to")
        assertEquals(3, graph.nodeCount)
        assertEquals(1, graph.nodeOf(2))
        assertEquals(1, graph.nodeOf(2L))
        assertEquals(1, graph.nodeOf(2.0))
        assertEquals(-1, graph.nodeOf(2.5))
        assertEquals(-1, graph.nodeOf("2"))
        assertEquals(1, links(1 to 1.0, 1L to 1.toShort()).graph("from", "to").nodeCount)
        assertEquals(3, links(2.5 to 2, Double.NaN to Double.NaN).graph("from", "to").nodeCount)
    }

    @Test
    fun strengthsAddUpTheWeights() {
        val graph = links("a" to "b", "b" to "c", "a" to "a", null to "c", "a" to "b").graph("from", "to")
        val weights = doubleArrayOf(1.0, 2.0, 100.0, 1000.0, 0.5)
        assertContentEquals(doubleArrayOf(1.5, 3.5, 2.0), graph.strengths(weights))
        assertContentEquals(doubleArrayOf(1.5, 2.0, 0.0), graph.strengths(weights, Direction.OUT))
        assertContentEquals(doubleArrayOf(0.0, 1.5, 2.0), graph.strengths(weights, Direction.IN))
        for (wrong in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertFailsWith<IllegalArgumentException> { graph.strengths(doubleArrayOf(1.0, wrong, 1.0, 1.0, 1.0)) }
        }
        assertFailsWith<IllegalArgumentException> { graph.strengths(doubleArrayOf(1.0)) }
    }

    @Test
    fun noLinks() {
        val none = links().graph("from", "to")
        assertEquals(0, none.nodeCount)
        assertEquals(0, none.linkCount)
        assertEquals(0, none.componentCount)
        assertEquals(0, none.components().size)
        assertEquals(0, none.degrees().size)
        val halves = links(null to "a", null to null).graph("from", "to")
        assertEquals(1, halves.nodeCount)
        assertEquals(1, halves.componentCount)
        assertFailsWith<IllegalArgumentException> { links("a" to "b").graph("from", "there") }
    }

    @Test
    fun aLongChainIsOneComponent() {
        val n = 100_000
        val table = columnStoreOf("from" to dataColumnOf(Int::class, (2..n).toList()), "to" to dataColumnOf(Int::class, (1 until n).toList()))
        assertEquals(1, table.graph("from", "to").componentCount)
    }

    /** Against the definition, on random graphs with parallel links, loops and links without an end. */
    @Test
    fun asByDefinition() {
        val random = Random(42)
        repeat(200) { round ->
            val keys = 1 + random.nextInt(30)
            val pairs = List(random.nextInt(60)) {
                (if (random.nextInt(10) == 0) null else random.nextInt(keys)) to (if (random.nextInt(10) == 0) null else random.nextInt(keys))
            }
            val graph = columnStoreOf("from" to dataColumnOf(Int::class, pairs.map { it.first }), "to" to dataColumnOf(Int::class, pairs.map { it.second }))
                .graph("from", "to", directed = round % 2 == 0)
            val nodes = (pairs.map { it.first } + pairs.map { it.second }).filterNotNull().distinct()
            assertEquals<List<Any?>>(nodes, (0 until graph.nodeCount).map { graph.keyOf(it) })
            val whole = pairs.filter { it.first != null && it.second != null }
            assertEquals(nodes.map { n -> whole.count { it.first != it.second && it.first == n } + whole.count { it.first != it.second && it.second == n } }, graph.degrees().toList())
            for ((i, n) in nodes.withIndex()) {
                val linked = whole.filter { it.first == n }.map { it.second } + whole.filter { it.second == n }.map { it.first }
                assertEquals(linked.filter { it != n }.toSet(), graph.neighbors(i).map { graph.keyOf(it) }.toSet())
            }
            // the parts, by following the links until nothing is added
            val part = IntArray(nodes.size) { -1 }
            var count = 0
            for (start in nodes.indices) {
                if (part[start] >= 0) continue
                val reached = mutableSetOf(nodes[start])
                do { val more = reached.addAll(whole.filter { it.first in reached || it.second in reached }.flatMap { listOf(it.first!!, it.second!!) }) } while (more)
                for (i in nodes.indices) if (nodes[i] in reached) part[i] = count
                count++
            }
            assertEquals(part.toList(), graph.components().toList())
            assertEquals(count, graph.componentCount)
        }
    }

    /** Texts that are nearly all different are held apart, not coded: numbered together, as the others one by one. */
    @Test
    fun textsMostlyDistinct() {
        val random = Random(3)
        val n = 20_000
        fun ends() = List(n) { if (random.nextInt(50) == 0) null else "k${random.nextInt(4 * n)}" }
        val from = ends()
        val to = ends()
        val table = columnStoreOf("from" to dataColumnOf(String::class, from), "to" to dataColumnOf(String::class, to))
        assertFalse(table.columnSlice("from")!!.column is DictionaryColumn<*>)
        val graph = table.graph("from", "to")
        val numbers = LinkedHashMap<Any?, Int>()
        for (key in from + to) if (key != null && key !in numbers) numbers[key] = numbers.size
        assertEquals<List<Any?>>(numbers.keys.toList(), (0 until graph.nodeCount).map { graph.keyOf(it) })
        for (i in 0 until n) {
            val whole = from[i] != null && to[i] != null
            assertEquals(if (whole) numbers.getValue(from[i]) else -1, graph.from(i))
            assertEquals(if (whole) numbers.getValue(to[i]) else -1, graph.to(i))
        }
        for ((key, number) in numbers) assertEquals(number, graph.nodeOf(key))
        assertEquals(-1, graph.nodeOf("none"))
    }

    /** The ends of a filter come from those of the whole, computed once, and not again for a change that keeps its rows. */
    @Test
    fun aFilterDoesNotNumberAgain() {
        val table = MutableColumnStoreDataFrame(columnStoreOf(
            "from" to dataColumnOf("a", "b", "c"), "to" to dataColumnOf("b", "c", "a"), "weight" to dataColumnOf(1, 2, 3),
        ))
        val (_, ends) = counted(table)
        val rows = table.filter("weight > 1")
        val filtered = FilteredEnds(ends, rows, null)
        val graph = Graph(true, filtered)
        assertContentEquals(intArrayOf(1, 1, 2), graph.degrees())
        graph.neighbors(1)
        assertEquals(1 to 1, ends.computed to filtered.computed)
        table.setValueAt(2, "weight", 9)
        graph.degrees()
        assertEquals(1 to 1, ends.computed to filtered.computed)
        table.setValueAt(0, "weight", 9)
        assertContentEquals(intArrayOf(2, 2, 2), graph.degrees())
        assertEquals(1 to 2, ends.computed to filtered.computed)
        table.setValueAt(0, "to", "d")
        assertEquals(4, graph.nodeCount)
        assertEquals(2 to 3, ends.computed to filtered.computed)
    }

    /** An end computed from another column of a data frame follows it. */
    @Test
    fun ofACalculatedColumn() {
        val table = MutableColumnStoreDataFrame(columnStoreOf("from" to dataColumnOf(1, 2), "to" to dataColumnOf(2, 3)))
        val wrapped = WrappedDataFrame<Int, String, Any?>(table)
        wrapped.addOriginalColumns()
        wrapped.addDerivedColumn(object : WrappedDataFrame.DerivedColumn<Int, String, Any?>("next", Int::class) {
            override fun getValue(dataFrame: WrappedDataFrame<Int, String, Any?>, r: Int): Any = dataFrame.getValueAt(r, "from") as Int + 10
        })
        val graph = wrapped.graph("next", "to")
        assertEquals(listOf<Any?>(11, 12, 2, 3), (0 until graph.nodeCount).map { graph.keyOf(it) })
        table.setValueAt(0, "from", 5)
        assertEquals(listOf<Any?>(15, 12, 2, 3), (0 until graph.nodeCount).map { graph.keyOf(it) })
    }

    private fun counted(table: DataFrame<Int, String, *>): Pair<Graph, TableEnds<String>> = TableEnds(table, "from", "to", null, null).let { Graph(true, it) to it }

    /** Nothing before the first question, one time for several of them, nothing again after a change elsewhere. */
    @Test
    fun computedOnceAndWhenAsked() {
        val table = MutableColumnStoreDataFrame(columnStoreOf(
            "from" to dataColumnOf("a", "b", "c"), "to" to dataColumnOf("b", "c", "a"), "weight" to dataColumnOf(1, 2, 3),
        ))
        val (graph, ends) = counted(table)
        assertEquals(0, ends.computed)
        graph.degrees()
        assertEquals(1, ends.computed)
        // counting links needs no index of them by node
        assertFalse(graph.isIndexed)
        graph.neighbors(0)
        assertTrue(graph.isIndexed)
        graph.components()
        graph.nodeOf("a")
        assertEquals(1, ends.computed)

        table.setValueAt(0, "weight", 10)
        graph.neighbors(0)
        assertEquals(1, ends.computed)
        assertTrue(graph.isIndexed)

        table.setValueAt(2, "to", "d")
        assertEquals(1, ends.computed)
        assertEquals(4, graph.nodeCount)
        assertEquals(2, ends.computed)
        assertContentEquals(intArrayOf(1, 2, 2, 1), graph.degrees())
        assertFalse(graph.isIndexed)
    }

    @Test
    fun aSnapshotStaysAsItIs() {
        val table = MutableColumnStoreDataFrame(columnStoreOf("from" to dataColumnOf("a", "b"), "to" to dataColumnOf("b", "c")))
        val graph = table.graph("from", "to")
        val before = graph.snapshot()
        table.setValueAt(1, "to", "a")
        assertEquals(2, graph.nodeCount)
        assertEquals(3, before.nodeCount)
        assertContentEquals(intArrayOf(1, 2, 1), before.degrees())
        assertEquals(1, before.componentCount)
    }

    /** What a caller does to an array it was given does not change the graph. */
    @Test
    fun theArraysAreTheCallers() {
        val graph = links("a" to "b").graph("from", "to")
        graph.degrees()[0] = 100
        graph.components()[1] = 100
        assertContentEquals(intArrayOf(1, 1), graph.degrees())
        assertContentEquals(intArrayOf(0, 0), graph.components())
    }

    /** The views of a table: renamed, sorted, filtered, and following it. */
    @Test
    fun ofViews() {
        val table = MutableColumnStoreDataFrame(columnStoreOf(
            "from" to dataColumnOf("a", "b", "c", "d"), "to" to dataColumnOf("b", "c", "d", "a"), "weight" to dataColumnOf(4, 3, 2, 1),
        ))
        val view = table.filter("weight > 1").sortBy("weight").rename("from" to "start")
        val graph = view.graph("start", "to")
        assertEquals(listOf<Any?>("c", "b", "a", "d"), (0 until graph.nodeCount).map { graph.keyOf(it) })
        assertContentEquals(intArrayOf(2, 2, 1, 1), graph.degrees())
        table.setValueAt(3, "weight", 9)
        assertContentEquals(intArrayOf(2, 2, 2, 2), graph.degrees())
    }
}
