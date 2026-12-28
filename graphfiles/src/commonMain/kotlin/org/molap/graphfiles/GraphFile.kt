/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graphfiles

import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.graph.ExperimentalGraphApi
import org.molap.network.MissingNodes
import org.molap.network.Network
import org.molap.network.networkOf

/**
 * What a graph file holds: its nodes and its links as tables, their attributes as columns of the type that the file says, or
 * of that of the values. Read by [readGraphml], [readGexf], [readPajek] and [readGml].
 *
 * The nodes have a column [ID] first, the links a column [SOURCE] and [TARGET]. What a format has a place for is in the
 * columns [LABEL], [WEIGHT], [X] and [Y]. An attribute whose name is taken gets a number: `Id 2`.
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class GraphFile internal constructor(
    val nodes: ColumnStoreDataFrame<Int, String>,
    val links: ColumnStoreDataFrame<Int, String>,
    /**
     * Whether the links have a direction. If only some do, it is true, and a column [DIRECTED] of the [links] says which.
     */
    val isDirected: Boolean,
) {
    /** The column of the [links] with their weight: that called so, whatever the case, or `value` as in many GML files. */
    val weight: String? = listOf(WEIGHT, "value").firstNotNullOfOrNull { name ->
        links.columns().firstOrNull { it.equals(name, ignoreCase = true) && links.getColumnClass(it) in NUMBERS }
    }

    /**
     * The network of the file. In one where only some links have a direction, those without are in it both ways, as two links.
     *
     * @param weight the column of the links with their weight, null for none
     * @param missing what to do with a link to a node that the file does not have
     */
    fun network(weight: String? = this.weight, missing: MissingNodes = MissingNodes.REFUSE): Network<String> =
        networkOf(nodes, ID, if (DIRECTED in links.columns()) bothWays() else links, SOURCE, TARGET, weight, isDirected, missing)

    private fun bothWays(): DataFrame<Int, String, Any?> {
        val directed = links.dataColumn(DIRECTED)
        val from = links.dataColumn(SOURCE)
        val to = links.dataColumn(TARGET)
        val back = (0 until links.rowCount).filter { directed[it] == false && from[it] != to[it] }
        return columnStoreOf(*links.columns().map { name ->
            val own = links.dataColumn(name)
            val other = when (name) { SOURCE -> to; TARGET -> from; else -> own }
            name to dataColumnOf(own.type, List(links.rowCount + back.size) { if (it < links.rowCount) own[it] else other[back[it - links.rowCount]] })
        }.toTypedArray())
    }

    companion object {
        const val ID = "Id"
        const val SOURCE = "Source"
        const val TARGET = "Target"
        const val LABEL = "Label"
        const val WEIGHT = "Weight"
        const val X = "X"
        const val Y = "Y"
        const val DIRECTED = "Directed"
        private val NUMBERS = setOf(Int::class, Long::class, Double::class)
    }
}
