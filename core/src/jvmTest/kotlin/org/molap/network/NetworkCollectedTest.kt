/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.network

import org.molap.dataframe.AppendableDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.graph.ExperimentalGraphApi
import org.molap.graph.Graph
import java.lang.ref.WeakReference
import kotlin.test.Test
import kotlin.test.assertEquals

class NetworkCollectedTest {
    /** The graph and the nodes of a filtered network, all that is left of it, are right during an event. */
    @Test
    fun aGraphThatOutlivesItsNetwork() {
        val links = AppendableDataFrame(listOf("a" to Int::class, "b" to Int::class, "w" to Int::class))
        for (i in 0 until 10) links.append(listOf(listOf(i, i + 1, i)))
        val some = columnStoreOf("id" to dataColumnOf(0, 1, 2))
        lateinit var network: WeakReference<Network<String>>
        fun make(): Pair<Graph, DataFrame<*, String, *>> {
            val filtered = networkOf(some, "id", links, "a", "b", missing = MissingNodes.ADD).filterLinks("w > 4")
            network = WeakReference(filtered)
            return filtered.graph to filtered.nodes
        }
        val (graph, nodes) = make()
        assertEquals(5, graph.linkCount)
        for (i in 0 until 50) if (network.get() != null) { System.gc(); Thread.sleep(10) }
        val seen = ArrayList<Int>()
        val listener = object : DataFrameListener<Any?, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Any?, String>) { seen.add(graph.linkCount) }
        }
        @Suppress("UNCHECKED_CAST")
        (nodes as DataFrame<Any?, String, *>).addDataFrameListener(listener)
        links.removeFirst(6)
        assertEquals(setOf(4), seen.toSet())
    }
}
