/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graphfiles

import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataFrame
import org.molap.dataframe.toColumnStore
import org.molap.graph.ExperimentalGraphApi
import org.molap.network.Network

/** A column to be written. */
internal class Attribute(val name: String, private val column: DataColumn<*>, isWeight: Boolean = false) {
    val type: Type = when (column.type) {
        Int::class, Short::class, Byte::class -> Type.INT
        Long::class -> Type.LONG
        Double::class, Float::class -> Type.DOUBLE
        Boolean::class -> Type.BOOLEAN
        // a weight can be of any class of numbers, as BigDecimal
        else -> if (isWeight && (0 until column.size).all { column[it] == null || column[it] is Number }) Type.DOUBLE else Type.TEXT
    }

    /** The value of the [row], null for none, NaN or an infinite number. */
    fun text(row: Int): String? = when (type) {
        Type.DOUBLE -> (column[row] as Number?)?.toDouble()?.takeIf { it.isFinite() }?.toString()
        else -> column[row]?.toString()
    }
}

/** A network to be written: the texts of the keys of its nodes, and the attributes of its nodes and links. */
@OptIn(ExperimentalGraphApi::class)
internal class Written<C>(network: Network<C>) {
    private val graph = network.apply { check() }.graph.snapshot()
    private val nodeTable: ColumnStoreDataFrame<Int, C> = network.nodes.toColumnStore()
    private val linkTable: ColumnStoreDataFrame<Int, C> = network.links.toColumnStore()

    private val weightKey: C? = network.weight

    /** The keys as they are, and as texts. */
    val keyColumn: DataColumn<*> = nodeTable.dataColumn(network.key)
    val keys: List<String> = List(nodeTable.rowCount) { keyColumn[it].toString() }
    val nodes: List<Attribute> = attributes(nodeTable, listOf(network.key))
    val links: List<Attribute> = attributes(linkTable, listOf(network.from, network.to))

    /** The weight of the links, and the other attributes of these. */
    val weight: Attribute? = network.weight?.let { Attribute(it.toString(), linkTable.dataColumn(it), isWeight = true) }
    val linksWithoutWeight: List<Attribute> = attributes(linkTable, listOfNotNull(network.from, network.to, network.weight))

    init {
        val all = HashSet<String>()
        for (key in keys) require(all.add(key)) { "Two nodes have the key $key when written as a text" }
    }

    /** Calls [action] with the row of each link in the table, and with the rows of its nodes. */
    inline fun forEachLink(action: (row: Int, from: Int, to: Int) -> Unit) {
        for (link in 0 until linkRows) if (from(link) >= 0) action(link, from(link), to(link))
    }

    fun hasParallelLinks(isDirected: Boolean): Boolean {
        val pairs = HashSet<Long>()
        forEachLink { _, from, to -> if (!pairs.add(if (isDirected || from < to) from.toLong() shl 32 or to.toLong() else to.toLong() shl 32 or from.toLong())) return true }
        return false
    }

    val linkRows: Int get() = graph.linkRows
    fun from(link: Int): Int = graph.from(link)
    fun to(link: Int): Int = graph.to(link)

    private fun attributes(table: DataFrame<Int, C, Any?>, without: List<C>): List<Attribute> {
        val names = HashSet<String>()
        val store = table as ColumnStoreDataFrame<Int, C>
        return store.columns().filter { it !in without }.map { column ->
            Attribute(uniqueName(store.getColumnName(column) ?: column.toString()) { it in names }.also { names.add(it) }, store.dataColumn(column), isWeight = table === linkTable && column == weightKey)
        }
    }

    companion object {
        /** The attribute called [name], whatever the case. */
        fun List<Attribute>.named(name: String, vararg types: Type): Attribute? = firstOrNull { it.name.equals(name, ignoreCase = true) && (types.isEmpty() || it.type in types) }
    }
}
