/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.network

import org.molap.dataframe.AbstractDataFrame
import org.molap.dataframe.ColumnSlice
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.ComputedFrame
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.dataframe.DataRow
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.Forgetful
import org.molap.dataframe.GroupAggregation
import org.molap.dataframe.GroupAggregations
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.NullMask
import org.molap.dataframe.SlicedDataFrame
import org.molap.dataframe.aggregated
import org.molap.dataframe.chosenAddresses
import org.molap.dataframe.canChange
import org.molap.dataframe.columnSlice
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.filter
import org.molap.dataframe.filterRows
import org.molap.dataframe.groups
import org.molap.dataframe.readValues
import org.molap.graph.Direction
import org.molap.graph.EndsSource
import org.molap.graph.ExperimentalGraphApi
import org.molap.graph.FilteredEnds
import org.molap.graph.Graph
import org.molap.graph.IntegrityException
import org.molap.graph.LongestWay
import org.molap.graph.NodeNumbers
import org.molap.graph.TableEnds
import org.molap.graph.dataColumnAt
import org.molap.graph.keyColumnOf
import org.molap.graph.requireColumns
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import org.molap.platform.Monitor
import org.molap.platform.WeakReference
import org.molap.platform.lock
import kotlin.concurrent.Volatile
import kotlin.reflect.KClass

/**
 * What to do with the links to a node that is not in the table of nodes.
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
enum class MissingNodes {
    /** The network is refused, with an [IntegrityException] that names the nodes. */
    REFUSE,

    /** The nodes are added after the others, with a key and no other value. */
    ADD,

    /** These links are left out. */
    DROP,
}

/**
 * The network of the [nodes], told by their [key], and of the [links] between them, the columns [from] and [to] of which
 * hold the keys of the nodes at their ends. The other columns are the attributes of the nodes and of the links.
 *
 * The two tables must fit together: each node has a key of its own, and each link has its two nodes among them, or else
 * [missing] says what to do. A link without a node at one of its ends (null) is allowed: it stays in the table, but
 * counts as no link. The node at its other end must be in the table all the same.
 *
 * @param weight the column of the links that holds their weight, a number from 0, for the measures that take one
 * @param directed whether the links have a direction
 * @throws IntegrityException if the tables do not fit together
 */
@ExperimentalGraphApi
fun <C> networkOf(
    nodes: DataFrame<*, C, *>,
    key: C,
    links: DataFrame<*, C, *>,
    from: C,
    to: C,
    weight: C? = null,
    directed: Boolean = true,
    missing: MissingNodes = MissingNodes.REFUSE,
): Network<C> {
    nodes.requireColumns(key)
    links.requireColumns(from, to)
    // the first to hear of a change
    val views = Views(nodes, links)
    val allNodes = if (missing == MissingNodes.ADD) withMissingNodes(nodes, key, links, from, to) else nodes
    val fitting = if (missing == MissingNodes.DROP) withoutMissingNodes(nodes, key, links, from, to) else links
    // not the tables given: a view among them that is told of the change of the other would choose its rows again (a sample)
    if (allNodes !== nodes) views.add(allNodes)
    if (fitting !== links) views.add(fitting)
    return Network(allNodes, key, fitting, from, to, weight, directed, TableEnds(fitting, from, to, allNodes, key), views).also { it.check() }
}

/**
 * The network of the [links] alone: its nodes are those that occur at their ends, in the order in which they first do, in
 * the column [from] and then in [to]. They have no attributes, only their key, in a column [key].
 */
@ExperimentalGraphApi
fun <C> networkOfLinks(links: DataFrame<*, C, *>, from: C, to: C, key: C, weight: C? = null, directed: Boolean = true): Network<C> {
    val views = Views(links)
    val ends = TableEnds(links, from, to, null, null)
    val nodes = ComputedFrame<C>(listOf(links)) { ends.ends().keys.let { ColumnStoreDataFrame(rows(it.size), listOf(key to it)) } }
    views.add(nodes)
    return Network(nodes, key, links, from, to, weight, directed, ends, views)
}

/**
 * Nodes and the links between them, in two tables that fit together, each with the attributes of its rows: see
 * [networkOf]. The [graph] is their structure: who is linked to whom.
 *
 * A network follows its tables: what is made of it is computed when read, and again after a change. If an edit of the
 * tables breaks the network (a link to a node that is not there, a key twice), reading what depends on it throws an
 * [IntegrityException] until it is repaired; [check] tells. A listener of a table that reads the network during the event of
 * an edit is to be added after the network is made: one added before hears of the edit before the network does. If the two
 * tables are views of one table, it is to be read after the event.
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class Network<C> internal constructor(
    /** The table of the nodes, a row each. */
    val nodes: DataFrame<*, C, *>,
    /** The column of the [nodes] that tells them apart. */
    val key: C,
    /** The table of the links, a row each. */
    val links: DataFrame<*, C, *>,
    /** The column of the [links] with the key of the node that they start from. */
    val from: C,
    /** The column of the [links] with the key of the node that they go to. */
    val to: C,
    /** The column of the [links] with their weight, if they have one. */
    val weight: C?,
    /** Whether the links have a direction. */
    val isDirected: Boolean,
    private val ends: EndsSource,
    private val views: Views,
) {
    init {
        if (weight != null) links.requireColumns(weight)
    }

    /**
     * The structure of the network, a view of it: always the same one, which computes nothing until it is asked, keeps
     * the links of each node and what takes long, and follows the network. Its nodes are numbered by the rows of [nodes], its links by those of [links].
     */
    val graph: Graph = Graph(isDirected, ends)

    /**
     * Whether the tables fit together, as they are now.
     *
     * @throws IntegrityException if not, naming the nodes in question
     */
    fun check() {
        ends.ends()
    }

    /**
     * The [nodes] with columns added for what the [measures] ask for: `network.nodes { degree(into = "links") }`. A data
     * frame that follows the network, its rows numbered from 0.
     */
    fun nodes(measures: NodeMeasures<C>.() -> Unit): DataFrame<Int, C, Any?> {
        return measured(NodeMeasures(nodes, links, weight).apply(measures).list.toList())
    }

    internal fun measured(asked: List<Pair<C, (Network<C>, Graph) -> DataColumn<*>>>): DataFrame<Int, C, Any?> =
        beside(asked.map { it.first }) { now -> asked.map { (_, measure) -> measure(this, now) } }

    /**
     * The [links] with columns added for what the [measures] ask for: `network.links { betweenness(into = "share") }`. A data
     * frame that follows the network, its rows numbered from 0.
     */
    fun links(measures: LinkMeasures<C>.() -> Unit): DataFrame<Int, C, Any?> {
        val asked = LinkMeasures(links).apply(measures).list.toList()
        return beside(asked.map { it.first }, links) { now -> asked.map { (_, measure) -> measure(this, now) } }
    }

    /** The [nodes], or the [table] of the links, with the columns [names] added, which [compute] gives for one state of the [graph]. */
    private fun beside(names: List<C>, table: DataFrame<*, C, *> = nodes, compute: (now: Graph) -> List<DataColumn<*>>): DataFrame<Int, C, Any?> {
        require(names.toSet().size == names.size) { "The same column twice in the measures: $names" }
        requireNew(names, table)
        return computed {
            val now = graph.snapshot()
            requireNew(names, table)
            val columns = table.columns().map { it to table.dataColumnAt(it) }
            ColumnStoreDataFrame(rows(if (table === links && table !== nodes) now.linkRows else now.nodeCount), columns + names.zip(compute(now)), names(table))
        }
    }

    private fun requireNew(names: List<C>, table: DataFrame<*, C, *> = nodes) {
        for (into in names) require(!table.columnIndex.contains(into)) { "The ${if (table === nodes) "nodes" else "links"} have a column $into already: pass into to name another" }
    }

    /**
     * The nodes around those of the keys [of], up to [hops] links away, with the number of links to the nearest of these in a
     * column [into], without them: `flights.neighbors("ZRH", hops = 2, into = "stops")`. The links are followed in the
     * [direction] given, both if not. A data frame that follows the network. Reading it throws an [IllegalArgumentException] if
     * there is no node of one of the keys.
     */
    fun neighbors(vararg of: Any?, hops: Int = 1, direction: Direction = Direction.BOTH, into: C): DataFrame<Int, C, Any?> {
        require(hops >= 0) { "A number of links from 0, not $hops" }
        val keys = of.toList()
        requireNew(listOf(into))
        return computed {
            val now = graph.snapshot()
            requireNew(listOf(into))
            val away = now.hops(*IntArray(keys.size) { nodeOf(now, keys[it]) }, limit = hops, direction = direction)
            val found = away.indices.filter { away[it] > 0 }.toIntArray()
            nodesAt(found, into, IntColumn(IntArray(found.size) { away[found[it]] }))
        }
    }

    /**
     * The links of the shortest way from the node of the key [start] to that of the key [end], one after the other:
     * `flights.shortestPath("ZRH", "HNL", length = "km")`. It is the way for which the numbers in the column [length] of the links
     * add up to the least, or without one that of the fewest links; the weight of the network is not used. No way goes through
     * a link without a length. No rows if there is no way, or if both are the same node.
     *
     * Without directions, a link may be followed from its second node to its first: its two keys are then those of the
     * nodes in the order of the way. A data frame that follows the network. Reading it throws an [IllegalArgumentException]
     * if there is no node of one of the keys.
     */
    fun shortestPath(start: Any?, end: Any?, length: C? = null): DataFrame<Int, C, Any?> {
        if (length != null) links.requireColumns(length)
        return computed {
            val now = graph.snapshot()
            val path = now.shortestPath(nodeOf(now, start), nodeOf(now, end), length?.let { lengths(it) })
            val rows = path?.links ?: IntArray(0)
            val columns = links.columns().map { column ->
                column to when {
                    isDirected || (column != from && column != to) -> ColumnSlice(links.dataColumnAt(column), rows).toDataColumn()
                    column == from -> ColumnSlice(nodes.dataColumnAt(key), IntArray(rows.size) { path!!.nodes[it] }).toDataColumn()
                    else -> ColumnSlice(nodes.dataColumnAt(key), IntArray(rows.size) { path!!.nodes[it + 1] }).toDataColumn()
                }
            }
            ColumnStoreDataFrame(rows(rows.size), columns, names(links))
        }
    }

    /**
     * The nodes of the longest way along the links, one after the other: for tasks and what they wait for, those that decide
     * when all is done. `plan.criticalPath("days", into = "done")` takes the numbers in the column [duration] of the nodes, how
     * long each takes, and gives in the column [into] when each is done; the numbers in a column [length] of the links are the time
     * between two tasks. With neither it is the way of the most links. A node without a duration, or a link without a length, takes none.
     *
     * A data frame that follows the network. Reading it throws an [IntegrityException] if the links go round in a circle.
     */
    fun criticalPath(duration: C? = null, length: C? = null, into: C): DataFrame<Int, C, Any?> {
        require(isDirected) { "Without directions no node comes before another" }
        if (duration != null) nodes.requireColumns(duration)
        if (length != null) links.requireColumns(length)
        requireNew(listOf(into))
        return computed {
            val now = graph.snapshot()
            requireNew(listOf(into))
            val longest = longestWay(now, duration, length)
            val found = longest.path?.nodes ?: IntArray(0)
            nodesAt(found, into, DoubleColumn(DoubleArray(found.size) { longest.ends[found[it]] }))
        }
    }

    internal fun longestWay(now: Graph, duration: C?, length: C?): LongestWay =
        now.longestWay(duration?.let { numbers(nodes, it, "duration of the node") }, length?.let { numbers(links, it, "length of the link") })

    /** The [found] nodes, with the values of a column [into] of theirs. */
    private fun nodesAt(found: IntArray, into: C, values: DataColumn<*>): ColumnStoreDataFrame<Int, C> {
        val columns = nodes.columns().map { it to ColumnSlice(nodes.dataColumnAt(it), found).toDataColumn() }
        return ColumnStoreDataFrame(rows(found.size), columns + (into to values), names(nodes))
    }

    internal fun nodeOf(now: Graph, key: Any?): Int = now.nodeOf(key).also { require(it >= 0) { "No node $key in the column ${this.key}" } }

    /** What [compute] makes of the two tables, which are one if the links are the rows of the nodes: a view that is told first. */
    internal fun computed(compute: () -> ColumnStoreDataFrame<Int, C>): DataFrame<Int, C, Any?> =
        ComputedFrame(if (nodes === links) listOf(nodes) else listOf(nodes, links), compute).also { views.add(it) }

    /**
     * The [nodes] with the aggregations of each and all the nodes below it, at any depth, or [below] it only: those that its
     * links lead down to, from a whole to its parts. `network.rollUp { countDistinct("supplier", into = "suppliers") }`. The
     * aggregations are those of `groupBy`, each into a column of a new name; a node counts once however many ways lead down to it,
     * and the rows of a group are in the order of the table. Where nothing is below, they are those of no rows: 0 for a sum or a
     * count, 1 for a product, NaN for a mean, a deviation, a variance or a correlation, null for the others.
     *
     * With a [quantity], a column of the links that says how much of the lower node is in one of the upper, each number
     * below counts as many times as there is of its node: `parts.rollUp("pieces") { sum("cost", into = "total") }` is what one of
     * each costs. The quantities are multiplied along each way down and added up. This is for [GroupAggregations.sum] only, and
     * only if asked for: the [weight] of the network is not used by itself.
     *
     * A data frame that follows the network. Reading it throws an [IntegrityException] if the links go round in a circle;
     * one from a node to itself is left out. Sums, counts and means where each node has one parent at most, smallest, largest, first and last values, and quantities
     * take one pass. The others repeat each row for every node above it, [limit] at most, beyond which reading them
     * throws an [IllegalArgumentException].
     */
    fun rollUp(quantity: C? = null, below: Boolean = false, limit: Int = MAXIMUM_PAIRS, aggregations: GroupAggregations<C>.() -> Unit): DataFrame<Int, C, Any?> {
        requireDirections()
        val asked = GroupAggregations<C>().apply(aggregations).list.toList()
        for (a in asked) for (c in listOf(a.column, a.other)) if (c != null) nodes.requireColumns(c)
        if (quantity != null) {
            links.requireColumns(quantity)
            for (a in asked) require(a.kind == GroupAggregation.Kind.SUM) { "Only a sum takes quantities, not ${a.kind} (${a.into})" }
        }
        return beside(asked.map { it.into }) { now ->
            val descent = now.descent()
            if (quantity == null) rolledUp(nodes, descent, below, limit, asked)
            else numbers(links, quantity, "quantity of the link").let { quantities -> asked.map { DoubleColumn(sumOfQuantities(nodes, descent, below, it.column!!, quantities)) } }
        }
    }

    /**
     * The nodes below the one of the key [of], each with how much of it there is in one of that, in a column [into]: the
     * numbers in the column [quantity] of the links (their weight if not given), how much of the lower node is in one of the
     * upper, multiplied along each way down and added up. `parts.quantities("bike", into = "pieces")` are the parts
     * of a bike, `holdings.quantities("Group", into = "share")` the shares that a group has through others.
     *
     * A quantity is a number from 0, and a link without one counts as 0; one from a node to itself is left out. A data frame that follows the network. Reading it
     * throws an [IntegrityException] if the links go round in a circle, and an [IllegalArgumentException] if there is no node [of].
     */
    fun quantities(of: Any?, into: C, quantity: C? = weight): DataFrame<Int, C, Any?> {
        requireDirections()
        requireNotNull(quantity) { "No quantity: give the column of the links that holds it" }
        links.requireColumns(quantity)
        requireNew(listOf(into))
        return computed {
            val now = graph.snapshot()
            val top = nodeOf(now, of)
            requireNew(listOf(into))
            val amounts = quantitiesIn(top, now.descent(), numbers(links, quantity, "quantity of the link"))
            val found = amounts.indices.filter { it != top && !(amounts[it] < 0) }.toIntArray()
            nodesAt(found, into, DoubleColumn(DoubleArray(found.size) { amounts[found[it]] }))
        }
    }

    private fun requireDirections() = require(isDirected) { "Without directions no node is below another" }

    /**
     * The links between groups of nodes, those of the same value in the [column] of the [nodes] (null one of them): a row for
     * each pair of groups with a link, their values in the columns [from] and [to], and the totals of its links that
     * [aggregations] asks for: `network.groupNodes("country") { sum("passengers") }`. Without directions, a link counts
     * for the same pair whichever way round it is. A data frame that follows the network.
     */
    fun groupNodes(column: C, aggregations: GroupAggregations<C>.() -> Unit): DataFrame<Int, C, Any?> {
        nodes.requireColumns(column)
        val asked = GroupAggregations<C>().apply(aggregations).list.toList()
        for (a in asked) for (c in listOf(a.column, a.other)) if (c != null) links.requireColumns(c)
        val names = listOf(from, to) + asked.map { it.into }
        require(names.toSet().size == names.size) { "The same column twice in the groups: $names (pass into to name an aggregation)" }
        return computed {
            val now = ends.ends()
            val groups = nodes.groups(listOf(column))
            val values = nodes.dataColumnAt(column)
            val rows = IntArray(now.from.count { it >= 0 })
            val fromRows = IntArray(rows.size)
            val toRows = IntArray(rows.size)
            var n = 0
            for (link in now.from.indices) {
                if (now.from[link] < 0) continue
                val a = groups.codes[now.from[link]]
                val b = groups.codes[now.to[link]]
                val swapped = !isDirected && a > b
                rows[n] = link
                fromRows[n] = groups.firsts[if (swapped) b else a]
                toRows[n++] = groups.firsts[if (swapped) a else b]
            }
            // the ends of the groups in a frame of their own: the aggregations read those of the links
            val pairs = columnStoreOf(FROM to ColumnSlice(values, fromRows).toDataColumn(), TO to ColumnSlice(values, toRows).toDataColumn())
            val byPair = pairs.groups(listOf(FROM, TO))
            val totals = aggregated(rowsOf(links, if (rows.size == links.rowCount) null else rows, asked), byPair, asked)
            val ends = listOf(from to FROM, to to TO).map { (into, end) -> into to pairs.dataColumnAt(end).slice(byPair.firsts) }
            ColumnStoreDataFrame(rows(byPair.count), ends + asked.indices.map { asked[it].into to totals[it] }, names(links).filterKeys { it == from || it == to })
        }
    }

    /** The network with only the links for which [predicate] is true, and all its nodes. */
    fun filterLinks(predicate: (DataRow<*, C>) -> Boolean): Network<C> = withLinks(links.filter { predicate(it) })

    /** The network with only the links for which the [expression] is true (as `filter` of a data frame), and all its nodes. */
    fun filterLinks(expression: String): Network<C> = withLinks(links.filter(expression))

    /** The network of the nodes for which [predicate] is true and of the links between them. */
    fun filterNodes(predicate: (DataRow<*, C>) -> Boolean): Network<C> = withNodes(nodes.filter { predicate(it) })

    /** The network of the nodes for which the [expression] is true (as `filter` of a data frame) and of the links between them. */
    fun filterNodes(expression: String): Network<C> = withNodes(nodes.filter(expression))

    /**
     * The network without the nodes of these [keys]. If they have links, these go too if [withLinks], and else the network
     * is refused.
     *
     * @throws IntegrityException if a link names one of the nodes, even a link without its other end, unless [withLinks]
     */
    fun withoutNodes(keys: Iterable<Any?>, withLinks: Boolean = false): Network<C> {
        val removed = NodeNumbers().also { for (k in keys) if (k != null) it.getOrPut(k, 0) }
        val kept = nodes.filterRows { df ->
            val values = df.readValues(key)
            values.indices.filter { removed.get(values[it]) < 0 }.toIntArray()
        }
        if (!withLinks) {
            views.add(kept)
            return Network(kept, key, links, from, to, weight, isDirected, TableEnds(links, from, to, kept, key), views).also { it.check() }
        }
        val rest = links.filterRows { df ->
            val a = df.readValues(from)
            val b = df.readValues(to)
            a.indices.filter { removed.get(a[it]) < 0 && removed.get(b[it]) < 0 }.toIntArray()
        }
        return part(kept, rest, FilteredEnds(ends, rest, kept, views))
    }

    private fun withLinks(kept: DataFrame<*, C, *>): Network<C> = part(nodes, kept, FilteredEnds(ends, kept, null, views))

    private fun withNodes(kept: DataFrame<*, C, *>): Network<C> {
        val between = Following(links, kept).filterRows {
            val now = ends.ends()
            val isKept = BooleanArray(now.nodeCount)
            for (node in checkNotNull(kept.chosenAddresses())) isKept[node] = true
            now.from.indices.filter { now.from[it] >= 0 && isKept[now.from[it]] && isKept[now.to[it]] }.toIntArray()
        }
        return part(kept, between, FilteredEnds(ends, between, kept, views))
    }

    private fun part(nodes: DataFrame<*, C, *>, links: DataFrame<*, C, *>, ends: EndsSource): Network<C> {
        // what was given to the network is not a view of its own
        if (nodes !== this.nodes) views.add(nodes)
        if (links !== this.links) views.add(links)
        return Network(nodes, key, links, from, to, weight, isDirected, ends, views)
    }

    /** The numbers in the column [weight] of the links, 0 where there is none. */
    internal fun weights(weight: C): DoubleArray = numbers(links, weight, "weight of the link")

    /** The numbers in the column [length] of the links, infinite where there is none: no way goes through. */
    internal fun lengths(length: C): DoubleArray = numbers(links, length, "length of the link", Double.POSITIVE_INFINITY)

    /** The numbers in the [column] of the [table], [none] where there is none. */
    private fun numbers(table: DataFrame<*, C, *>, column: C, what: String, none: Double = 0.0): DoubleArray {
        table.requireColumns(column)
        val slice = table.columnSlice(column)
        val numbers = DoubleArray(table.rowCount)
        // any other column may hold values that are not of its class
        val isNumeric = slice != null && slice.column.let { it is DoubleColumn || it is IntColumn || it is LongColumn }
        if (isNumeric && slice.readDoubles(numbers)) {
            for (row in numbers.indices) if (numbers[row].isNaN() && slice.isNull(row)) numbers[row] = none
            return numbers
        }
        val values = table.readValues(column)
        for (row in numbers.indices) {
            val value = values[row]
            numbers[row] = if (value == null) none else requireNotNull(value as? Number) { "The $what in row $row is not a number: $value" }.toDouble()
        }
        return numbers
    }

    override fun toString(): String = "Network(${if (isDirected) "directed" else "undirected"}, nodes by $key, links from $from to $to)"
}

/**
 * The measures of the nodes of a network that [Network.nodes] adds to them, each into a column of the name given.
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class NodeMeasures<C> internal constructor(private val nodes: DataFrame<*, C, *>, private val links: DataFrame<*, C, *>, private val weight: C?) {
    internal val list = ArrayList<Pair<C, (Network<C>, Graph) -> DataColumn<*>>>()

    /** The number of links of the node, without those to itself: an Int. */
    fun degree(into: C, direction: Direction = Direction.BOTH) {
        list.add(into to { _, graph -> IntColumn(graph.degrees(direction)) })
    }

    /** The number of nodes that the node is linked to, whatever the direction: each once, and without itself, an Int. */
    fun neighbors(into: C) {
        list.add(into to { _, graph -> IntColumn(graph.neighborCounts()) })
    }

    /**
     * The sum of the weights of the links of the node, without those to itself, in the column [weight] of the links, or
     * that of the network if not given: a Double. A link without a weight adds nothing.
     */
    fun strength(into: C, direction: Direction = Direction.BOTH, weight: C? = null) {
        val column = requireNotNull(weight ?: this.weight) { "No weight: give the column of the links that holds it" }
        links.requireColumns(column)
        list.add(into to { network, graph -> DoubleColumn(graph.strengths(network.weights(column), direction)) })
    }

    /** The connected part that the node belongs to, by its number from 0, the links followed in both directions: an Int. */
    fun components(into: C) {
        list.add(into to { _, graph -> IntColumn(graph.components()) })
    }

    /**
     * The part that the node belongs to in which every node leads to every other along the directions of the links, by its
     * number from 0: an Int. Without directions the same as [components].
     */
    fun strongComponents(into: C) {
        list.add(into to { _, graph -> IntColumn(graph.strongComponents()) })
    }

    /**
     * How far the node is [from] the one of this key, by the shortest way: the numbers in the column [length] of the links
     * added up, or the number of links if not given. A Double, null if there is no way. A link without a length is on none. With the
     * [direction] [Direction.IN] the links are followed backwards: how far it is from the node to the one of the key.
     */
    fun distance(from: Any?, into: C, length: C? = null, direction: Direction = Direction.OUT) {
        if (length != null) links.requireColumns(length)
        list.add(into to { network, graph ->
            val distances = graph.distances(network.nodeOf(graph, from), length?.let { network.lengths(it) }, direction)
            DoubleColumn(DoubleArray(distances.size) { if (distances[it] == Double.POSITIVE_INFINITY) 0.0 else distances[it] }, NullMask.of(distances.size) { distances[it] == Double.POSITIVE_INFINITY })
        })
    }

    /**
     * The PageRank of the node, a Double: the share of its time that a walker spends there who follows the links by their
     * weights, those in the column [weight] or that of the network, all alike if there is none, and starts anew with the probability 1 - [damping],
     * at any node or at one of the keys [from]. All the ranks add up to 1. See [Graph.pageRank].
     */
    fun pageRank(into: C, weight: C? = null, damping: Double = 0.85, from: Iterable<Any?>? = null) {
        if (weight != null) links.requireColumns(weight)
        val starts = from?.toList()
        list.add(into to { network, graph ->
            val nodes = starts?.let { keys -> IntArray(keys.size) { network.nodeOf(graph, keys[it]) } }
            DoubleColumn(graph.pageRank((weight ?: network.weight)?.let { network.weights(it) }, damping, nodes).ranks)
        })
    }

    /**
     * How much the node lies between the others, a Double: the share of the pairs of other nodes whose shortest way passes
     * through it. The ways are the shortest by the numbers in the column [length] of the links, more than 0, or by the number of links if not
     * given; the weight of the network is not used. A link without a length is on none.
     *
     * This takes long in a large network (see [Graph.centrality]): with [samples] the ways are taken from as many nodes
     * only, which gives an estimate.
     */
    fun betweenness(into: C, length: C? = null, samples: Int? = null) {
        if (length != null) links.requireColumns(length)
        list.add(into to { network, graph -> DoubleColumn(graph.keptCentrality(length?.let { network.lengths(it) }, samples).betweenness) })
    }

    /**
     * How near the others are to the node, a Double: the mean of 1 / the length of the shortest way from each of them to it, 0
     * where there is none. It takes [length] and [samples] as [betweenness] does; both together take the time of one.
     */
    fun closeness(into: C, length: C? = null, samples: Int? = null) {
        if (length != null) links.requireColumns(length)
        list.add(into to { network, graph -> DoubleColumn(graph.keptCentrality(length?.let { network.lengths(it) }, samples).closeness) })
    }

    /** The largest k such that the node is in a part of the network where each has k neighbors at least: an Int. */
    fun cores(into: C) {
        list.add(into to { _, graph -> IntColumn(graph.cores()) })
    }

    /** How many triangles of nodes linked with each other the node is a corner of: a Long. */
    fun triangles(into: C) {
        list.add(into to { _, graph -> LongColumn(graph.triangles()) })
    }

    /** The share of the pairs of neighbors of the node that are linked with each other: a Double, 0 with fewer than two neighbors. */
    fun clustering(into: C) {
        list.add(into to { _, graph -> DoubleColumn(graph.clustering()) })
    }

    /**
     * The community of the node, by its number from 0: an Int. The nodes of a community are linked more among themselves than with
     * the others, by the weights in the column [weight] or that of the network, all alike if there is none. More of a [resolution] than
     * 1 gives more and smaller communities, less than 1 fewer and larger ones. See [Graph.communities].
     */
    fun communities(into: C, weight: C? = null, resolution: Double = 1.0) {
        if (weight != null) links.requireColumns(weight)
        require(resolution > 0.0 && resolution < Double.POSITIVE_INFINITY) { "The resolution is a number more than 0, not $resolution" }
        list.add(into to { network, graph -> IntColumn(graph.keptCommunities((weight ?: network.weight)?.let { network.weights(it) }, resolution).groups) })
    }

    /** As [communities], by the older Louvain method, whose communities can be in several pieces: an Int. See [Graph.louvain]. */
    fun louvain(into: C, weight: C? = null) {
        if (weight != null) links.requireColumns(weight)
        list.add(into to { network, graph -> IntColumn(graph.keptLouvain((weight ?: network.weight)?.let { network.weights(it) }).groups) })
    }

    /**
     * The place of the node in an order in which each comes after all those that lead to it, from 0: an Int. Reading it throws an
     * [IntegrityException] if the links go round in a circle.
     */
    fun topologicalOrder(into: C) {
        list.add(into to { _, graph ->
            val order = graph.topologicalOrder()
            val places = IntArray(order.size)
            for (place in order.indices) places[order[place]] = place
            IntColumn(places)
        })
    }

    /**
     * How long the longest way to the node is, a Double: the numbers in the column [duration] of the nodes on it, its own
     * included, and in the column [length] of the links added up, or without both the number of its links. For tasks and what they wait
     * for: when each is done at the earliest. See [Network.criticalPath].
     */
    fun longestWay(into: C, duration: C? = null, length: C? = null) {
        if (duration != null) nodes.requireColumns(duration)
        if (length != null) links.requireColumns(length)
        list.add(into to { network, graph -> DoubleColumn(network.longestWay(graph, duration, length).ends) })
    }
}

/**
 * The measures of the links of a network that [Network.links] adds to them, each into a column of the name given.
 *
 * @author Luc Girardin
 */
@ExperimentalGraphApi
class LinkMeasures<C> internal constructor(private val links: DataFrame<*, C, *>) {
    internal val list = ArrayList<Pair<C, (Network<C>, Graph) -> DataColumn<*>>>()

    /**
     * The share of the pairs of nodes whose shortest way takes the link: a Double. It takes the column [length] of the links and
     * [samples] as [NodeMeasures.betweenness] does.
     */
    fun betweenness(into: C, length: C? = null, samples: Int? = null) {
        if (length != null) links.requireColumns(length)
        list.add(into to { network, graph -> DoubleColumn(graph.keptCentrality(length?.let { network.lengths(it) }, samples).linkBetweenness) })
    }
}

/** The columns of the groups at the two ends of a link, while they are counted. */
private const val FROM = 0
private const val TO = 1

/**
 * The views that a network is read through. They are told of a change of the [tables] before any listener of the network,
 * as this one is the first to follow the tables: one that reads the network during the event would else find some of the
 * views as they were, the event not having reached them yet, with rows that are gone. Tables that are themselves views of one
 * table are beyond it, as they are for a join: such a network is read after the event, not during it.
 *
 * @author Luc Girardin
 */
internal class Views(private vararg val tables: DataFrame<*, *, *>) {
    @Volatile
    private var views: List<WeakReference<Forgetful>> = emptyList()

    // held here: the tables only hold it weakly
    private val listener = object : DataFrameListener<Any?, Any?> {
        override fun dataFrameChanged(event: DataFrameEvent<Any?, Any?>) {
            for (view in views) view.get()?.forget()
        }
    }

    init {
        @Suppress("UNCHECKED_CAST")
        for (table in tables) (table as DataFrame<Any?, Any?, Any?>).addWeakDataFrameListener(listener)
    }

    fun add(view: DataFrame<*, *, *>) {
        // nothing to tell them where the tables do not change
        if (view !is Forgetful || tables.all { (it as? AbstractDataFrame<*, *, *>)?.isStill == true } || views.any { it.get() === view }) return
        lock(monitor) { views = views.filter { it.get() != null } + WeakReference(view) }
    }

    private val monitor = Monitor()
}

/** The [rows] of the [table], all if null, with only the columns that the [aggregations] read. */
internal fun <C> rowsOf(table: DataFrame<*, C, *>, rows: IntArray?, aggregations: List<GroupAggregation<C>>): ColumnStoreDataFrame<Int, C> {
    val read = if (aggregations.any { it.kind == GroupAggregation.Kind.CUSTOM }) table.columns().toList()
    else aggregations.flatMap { listOfNotNull(it.column, it.other) }.distinct()
    return ColumnStoreDataFrame(rows(rows?.size ?: table.rowCount), read.map { c ->
        val all = table.dataColumnAt(c)
        c to if (rows == null) all else ColumnSlice(all, rows).toDataColumn()
    }, names(table))
}

internal fun rows(count: Int): UniqueIndex<Int> = IntegerRangeUniqueIndex(0, count - 1)

/** The names of the columns of the [frame] that are not their key. */
private fun <C> names(frame: DataFrame<*, C, *>): Map<C, String> {
    val names = HashMap<C, String>()
    for (column in frame.columns()) frame.getColumnName(column)?.let { if (it != column?.toString()) names[column] = it }
    return names
}

/** The [nodes] and, after them, those that the links have at their ends but the nodes do not. */
internal fun <C> withMissingNodes(nodes: DataFrame<*, C, *>, key: C, links: DataFrame<*, C, *>, from: C, to: C): DataFrame<*, C, *> =
    ComputedFrame(if (nodes === links) listOf(nodes) else listOf(nodes, links)) {
        val missing = missingNodes(nodes, key, links, from, to)
        val n = nodes.rowCount
        val addresses = IntArray(n + missing.size) { if (it < n) it else -1 }
        ColumnStoreDataFrame(rows(addresses.size), nodes.columns().map { column ->
            val values = nodes.dataColumnAt(column)
            column to when {
                missing.isEmpty() -> values
                column == key -> keyColumnOf(List(n) { values[it] } + missing, setOf(nodes.getColumnClass(key), links.getColumnClass(from), links.getColumnClass(to)))
                else -> ColumnSlice(values, addresses).toDataColumn()
            }
        }, names(nodes))
    }

/** The [links] without those that have a node at one of their ends that is not among the [nodes]. */
private fun <C> withoutMissingNodes(nodes: DataFrame<*, C, *>, key: C, links: DataFrame<*, C, *>, from: C, to: C): DataFrame<*, C, *> =
    Following(links, nodes).filterRows { df ->
        val known = NodeNumbers().also { for (k in nodes.readValues(key)) if (k != null) it.getOrPut(k, 0) }
        val a = df.readValues(from)
        val b = df.readValues(to)
        a.indices.filter { (a[it] == null || known.get(a[it]) >= 0) && (b[it] == null || known.get(b[it]) >= 0) }.toIntArray()
    }

/** The keys at the ends of the [links] that are not among the [nodes], in the order in which they first occur. */
private fun <C> missingNodes(nodes: DataFrame<*, C, *>, key: C, links: DataFrame<*, C, *>, from: C, to: C): List<Any?> {
    val known = NodeNumbers().also { for (k in nodes.readValues(key)) if (k != null) it.getOrPut(k, 0) }
    val missing = ArrayList<Any?>()
    for (column in listOf(from, to).distinct()) for (value in links.readValues(column)) {
        if (value != null && known.get(value) < 0) {
            known.getOrPut(value, 0)
            missing.add(value)
        }
    }
    return missing
}

/**
 * The [source], announcing a change also when [other] changes: for the views of a table whose rows depend on another one.
 *
 * @author Luc Girardin
 */
private class Following<R, C, V>(private val source: DataFrame<R, C, V>, private val other: DataFrame<*, *, *>) : AbstractDataFrame<R, C, V>(), SlicedDataFrame<C> {
    // held here: the tables only hold them weakly
    private val sourceListener = object : DataFrameListener<R, C> {
        override fun dataFrameChanged(event: DataFrameEvent<R, C>) = notifyDataFrameChanged(event)
    }
    private val otherListener = object : DataFrameListener<Any?, Any?> {
        override fun dataFrameChanged(event: DataFrameEvent<Any?, Any?>) = notifyDataFrameChanged(DataFrameEvent(null, null, true))
    }

    init {
        source.addWeakDataFrameListener(sourceListener)
        @Suppress("UNCHECKED_CAST")
        (other as DataFrame<Any?, Any?, Any?>).addWeakDataFrameListener(otherListener)
    }

    override val isStill: Boolean get() = listOf(source, other).all { (it as? AbstractDataFrame<*, *, *>)?.isStill == true }
    override val canChange: Boolean get() = listOf(source, other).any { it.canChange }

    override val rowIndex: UniqueIndex<R> get() = source.rowIndex
    override val columnIndex: UniqueIndex<C> get() = source.columnIndex
    override fun getRowClass(row: R): KClass<*>? = source.getRowClass(row)
    override fun getColumnClass(column: C): KClass<*> = source.getColumnClass(column)
    override fun getColumnName(column: C): String? = source.getColumnName(column)
    override fun isAvailable(column: C): Boolean = source.isAvailable(column)
    override fun getValueAt(row: R, column: C): V = source.getValueAt(row, column)
    override fun columnSlice(column: C): ColumnSlice? = source.columnSlice(column)
}
