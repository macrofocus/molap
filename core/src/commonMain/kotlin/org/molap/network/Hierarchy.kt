/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.network

import org.molap.dataframe.BooleanColumn
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataFrame
import org.molap.dataframe.GroupAggregations
import org.molap.dataframe.IntColumn
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.withComputedColumn
import org.molap.graph.ExperimentalGraphApi
import org.molap.graph.Graph
import org.molap.graph.IntegrityException
import org.molap.graph.TableEnds
import org.molap.graph.dataColumnAt
import org.molap.graph.requireColumns

/**
 * The hierarchy of the rows of the data frame, each told by its key in the column [id], and below the one whose key it has
 * in the column [parent]: employees and their managers, folders, accounts. A row without a parent (null, or its own key)
 * is at the top; there can be several.
 *
 * Each row must have a key of its own, no row be below itself, and each parent be a row, or else [missing] says what to do:
 * with [MissingNodes.ADD] it becomes one, at the top, with a key and no other value, and with [MissingNodes.DROP] the rows
 * that name it are at the top.
 *
 * Where a row can have several parents, as in a list of parts, these are links in a table of their own: see [networkOf],
 * [Network.rollUp] and [Network.quantities].
 *
 * @throws IntegrityException if the rows are not a hierarchy, with the keys in question
 */
@ExperimentalGraphApi
fun <C> DataFrame<*, C, *>.hierarchy(id: C, parent: C, missing: MissingNodes = MissingNodes.REFUSE): Hierarchy<C> {
    requireColumns(id, parent)
    // the first to hear of a change
    val views = Views(this)
    val nodes = if (missing == MissingNodes.ADD) withMissingNodes(this, id, this, parent, parent) else this
    views.add(nodes)
    val ends = TableEnds(this, parent, id, nodes, id, rowsAreNodes = true, dropMissing = missing == MissingNodes.DROP)
    return Hierarchy(Network(nodes, id, this, parent, id, null, true, ends, views)).also { it.check() }
}

/**
 * Rows of which each is below another, or at the top: see [hierarchy].
 *
 * A hierarchy follows its table: what is made of it is computed when read, and again after a change. If an edit breaks it (a
 * parent that is not there, a row below itself), reading what depends on it throws an [IntegrityException] until it is
 * repaired; [check] tells. A listener of the table that reads the hierarchy during the event of an edit is to be added after
 * the hierarchy is made: one added before hears of the edit before the hierarchy does.
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class Hierarchy<C> internal constructor(private val network: Network<C>) {
    /** The rows: those of the table and, if asked for, the parents that were missing in it. */
    val nodes: DataFrame<*, C, *> get() = network.nodes

    /** The column of the key of each row. */
    val id: C get() = network.key

    /** The column of the key of the row above each. */
    val parent: C get() = network.from

    /**
     * The structure of the hierarchy, a view of it: a link from each row down to those right below it. The link to a row
     * has the number of the row, its position in [nodes].
     */
    val graph: Graph get() = network.graph

    /**
     * Whether the rows are a hierarchy, as they are now.
     *
     * @throws IntegrityException if not, naming the rows in question
     */
    fun check() {
        graph.descent()
    }

    /**
     * The [nodes] with columns added for what the [measures] ask for: `hierarchy.nodes { level(into = "level") }`. A data
     * frame that follows the hierarchy, its rows numbered from 0.
     */
    fun nodes(measures: HierarchyMeasures<C>.() -> Unit): DataFrame<Int, C, Any?> = network.measured(HierarchyMeasures(nodes).apply(measures).list.toList())

    /**
     * The [nodes] with the aggregations of each row and all those below it, at any depth, or [below] it only:
     * `staff.hierarchy("employee", "manager").rollUp { sum("salary", into = "salaries") }`. See [Network.rollUp].
     */
    fun rollUp(quantity: C? = null, below: Boolean = false, limit: Int = MAXIMUM_PAIRS, aggregations: GroupAggregations<C>.() -> Unit): DataFrame<Int, C, Any?> =
        network.rollUp(quantity, below, limit, aggregations)

    /**
     * The rows below the one of the key [of], each with how much of it there is in one of that, in a column [into]: the
     * numbers in the column [quantity] of the rows, how much of each there is in its parent, multiplied along the way down.
     * See [Network.quantities].
     */
    fun quantities(of: Any?, into: C, quantity: C): DataFrame<Int, C, Any?> = network.quantities(of, into, quantity)

    /**
     * The [measured] nodes of the hierarchy with the paths of [HierarchyMeasures.path] at their end, made when first read: they can be long. If
     * too long, [fail] is told.
     */
    internal fun withPaths(measured: DataFrame<Int, C, Any?>, into: C, column: C?, separator: String, fail: (String) -> Nothing): DataFrame<Int, C, Any?> =
        measured.withComputedColumn(into, String::class) {
            try {
                pathsOf(graph.snapshot(), nodes.dataColumnAt(column ?: id), separator)
            } catch (e: IllegalArgumentException) {
                fail(e.message ?: "$e")
            }
        }

    /**
     * A row for each row of the hierarchy with each one above it, and with itself if [self]: the keys of the two, in the columns
     * [above] and [below], and how many [levels] are between them. The table function of SQL.
     */
    internal fun pairs(above: C, below: C, levels: C, self: Boolean): DataFrame<Int, C, Any?> = network.computed {
        val descent = graph.snapshot().descent()
        val count = descent.levels.sumOf { it.toLong() } + if (self) descent.levels.size else 0
        require(count <= MAXIMUM_PAIRS) { "There are $count pairs of a row and one above it, more than $MAXIMUM_PAIRS: take fewer rows" }
        val pairs = descent.pairs(strict = !self, MAXIMUM_PAIRS)
        val nodeOf = IntArray(pairs.groups.count)
        for (node in pairs.groupOf.indices) if (pairs.groupOf[node] >= 0) nodeOf[pairs.groupOf[node]] = node
        val aboveRows = IntArray(pairs.rows.size) { nodeOf[pairs.groups.codes[it]] }
        val keys = nodes.dataColumnAt(id)
        ColumnStoreDataFrame(
            rows(aboveRows.size),
            listOf(above to keys.slice(aboveRows), below to keys.slice(pairs.rows), levels to IntColumn(IntArray(aboveRows.size) { descent.levels[pairs.rows[it]] - descent.levels[aboveRows[it]] })),
        )
    }

    override fun toString(): String = "Hierarchy(rows by $id below $parent)"
}

/**
 * The measures of the rows of a hierarchy that [Hierarchy.nodes] adds to them, each into a column of the name given.
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class HierarchyMeasures<C> internal constructor(private val nodes: DataFrame<*, C, *>) {
    internal val list = ArrayList<Pair<C, (Network<C>, Graph) -> DataColumn<*>>>()

    /** How many rows are above the row: 0 at the top, an Int. */
    fun level(into: C) {
        list.add(into to { _, graph -> IntColumn(graph.descent().levels) })
    }

    /**
     * The way from the top down to the row, as text: the values of the [column] (the keys if not given) of the rows on it,
     * with the [separator] between them, a null as an empty text. Paths of more than a billion characters together, as only
     * a very deep hierarchy has them, are refused with an [IllegalArgumentException] when the result is read.
     */
    fun path(into: C, column: C? = null, separator: String = "/") {
        if (column != null) nodes.requireColumns(column)
        list.add(into to { hierarchy, graph ->
            pathsOf(graph, hierarchy.nodes.dataColumnAt(column ?: hierarchy.key), separator)
        })
    }

    /** The value in the [column] (the key if not given) of the row at the top above the row, its own if it is at the top. */
    fun root(into: C, column: C? = null) {
        if (column != null) nodes.requireColumns(column)
        list.add(into to { hierarchy, graph ->
            val descent = graph.descent()
            val parents = descent.parents!!
            val roots = IntArray(parents.size) { it }
            for (row in descent.order) if (parents[row] >= 0) roots[row] = roots[parents[row]]
            hierarchy.nodes.dataColumnAt(column ?: hierarchy.key).slice(roots)
        })
    }

    /** Whether no row is below the row: a Boolean. */
    fun leaf(into: C) {
        list.add(into to { _, graph -> sumsOfInts(graph.descent(), strict = true).let { below -> BooleanColumn(BooleanArray(below.size) { below[it] == 0 }) } })
    }

    /** How many rows are below the row, at any depth: an Int. */
    fun descendants(into: C) {
        list.add(into to { _, graph -> IntColumn(sumsOfInts(graph.descent(), strict = true)) })
    }
}

/** The most characters that the paths of a hierarchy may have together. */
private const val MAXIMUM_PATHS = 1_000_000_000L

@OptIn(ExperimentalGraphApi::class)
private fun pathsOf(graph: Graph, names: DataColumn<*>, separator: String): DataColumn<*> {
    val descent = graph.descent()
    val parents = descent.parents!!
    val texts = Array(parents.size) { names[it]?.toString() ?: "" }
    // a long chain has paths as long as its square: counted before they are made
    val lengths = LongArray(texts.size)
    var total = 0L
    for (row in descent.order) {
        lengths[row] = texts[row].length + if (parents[row] >= 0) lengths[parents[row]] + separator.length else 0L
        total += lengths[row]
    }
    require(total <= MAXIMUM_PATHS) { "The paths of ${texts.size} rows would have $total characters, more than $MAXIMUM_PATHS: take them of a column with shorter texts" }
    for (row in descent.order) if (parents[row] >= 0) texts[row] = texts[parents[row]] + separator + texts[row]
    return dataColumnOf(String::class, texts.asList())
}
