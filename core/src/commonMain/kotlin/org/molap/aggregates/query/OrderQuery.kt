/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.platform.Kept
import org.molap.collection.UniversalComparator
import org.molap.aggregates.aggregation.Aggregation
import org.molap.aggregates.cube.Dimensions
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import kotlin.reflect.KClass

/**
 * The groups of the [query] in the order of the values of the aggregations given (all those of the query if none is),
 * the groups of different parents in that of their parents first: by the values of these over the rows of the groups that
 * the query has, not those that its dices leave out. Equal ones are in the order in which they first appear in the query,
 * the groups of a parent always together. Its columns are those of the query.
 *
 * @author Luc Girardin
 */
class OrderQuery(query: Query, aggregations: Array<Aggregation<Any?>>) : AbstractQuery() {
    private val query: Query
    private val orderedBy: Array<Aggregation<Any?>> = aggregations
    override val aggregations: Array<Aggregation<Any?>>
    get() {
        return query.aggregations
    }
    override val kept = Kept(changes) { ordered() }
    override val groups: List<Group>
        get() = kept.value
    private val universalComparator: Comparator<Any?> = UniversalComparator()
    /** Follows the query that this one is made from. */
    val queryListener: QueryListener = object : QueryListener {
        override fun queryChanged() {
            isDirty = true
            notifyQueryChanged()
        }
    }

    private fun ordered(): List<Group> {
        val order = GroupOrder()
        val groups: List<RankedGroup> = query.groups!!.mapIndexed { i, group -> order.ranked(group as Group, 0, i) }
        return groups.sortedWith(order).map { it.group }
    }

    /**
     * A group [level] levels above those of the query, its values kept once read, and its [parent] (null for a group of
     * the first level). The [rank] is in the order in which the groups of the level first appear in the query.
     */
    private class RankedGroup(val group: Group, val level: Int, val rank: Int, val parent: RankedGroup?) {
        /** Those of the first aggregations, as many as compared: a pivot may have thousands of columns. */
        val values: MutableList<Any?> = ArrayList(1)
    }

    /**
     * The order of one run, in which the totals of the parents are found, and each value read, once, when first
     * compared: a query of the parents would each time add a listener to that of the groups.
     */
    private inner class GroupOrder : Comparator<RankedGroup> {
        val aggregations: Array<Aggregation<Any?>> = if (orderedBy.isEmpty()) query.aggregations else orderedBy
        private val parents: MutableMap<Group, RankedGroup> = HashMap()

        /** The values of the parents of the groups, of the parents of those, and so on, as far as compared. */
        private val totals: MutableList<(Group, Aggregation<Any?>) -> Any?> = ArrayList()

        fun ranked(group: Group, level: Int, rank: Int): RankedGroup {
            val parent = if (group.pathLength > 1) {
                val above: Group = group.drillUp()!!
                parents.getOrPut(above) { ranked(above, level + 1, parents.size) }
            } else {
                null
            }
            return RankedGroup(group, level, rank, parent)
        }

        override fun compare(a: RankedGroup, b: RankedGroup): Int {
            if (a.parent != null && b.parent != null && a.parent !== b.parent) {
                val c = compare(a.parent, b.parent)
                if (c != 0) {
                    return c
                }
            }
            for (i in aggregations.indices) {
                val compare: Int = universalComparator.compare(value(a, i), value(b, i))
                if (compare != 0) {
                    return compare
                }
            }
            val x: Int = a.group.pathLength
            val y: Int = b.group.pathLength
            // parents of equal values too are one before the other, or their groups would be mixed
            return if (x < y) -1 else if (x == y) a.rank.compareTo(b.rank) else 1
        }

        private fun value(ranked: RankedGroup, i: Int): Any? {
            // the aggregations are compared in their order: the values before this one are already read
            if (i == ranked.values.size) {
                ranked.values.add(
                    if (ranked.level == 0) {
                        query.getValue(ranked.group, aggregations[i])
                    } else {
                        totals(ranked.level)(ranked.group, aggregations[i])
                    }
                )
            }
            return ranked.values[i]
        }

        private fun totals(level: Int): (Group, Aggregation<Any?>) -> Any? {
            while (totals.size < level) {
                totals.add(this@OrderQuery.totals(totals.size + 1))
            }
            return totals[level - 1]
        }
    }

    // Made from the query itself: its groups are then in their own order, and those of a pivot keep its columns
    override fun drillDown(vararg columns: Any?): Query = query.drillDown(*columns)
    override fun drillUp(): Query = query.drillUp()
    override fun slice(value: Any?): Query = query.slice(value)
    override fun dice(valuesSets: Set<Any?>?): Query = query.dice(valuesSets)
    override fun collapse(): Query = query.collapse()
    override fun pivot(aggregation: Aggregation<Any?>?): Query = query.pivot(aggregation)
    override fun pivot(aggregation: Aggregation<Any?>?, columns: Array<Any?>?): Query? = query.pivot(aggregation, columns)
    override fun on(vararg cuboids: Cuboid): Query = query.on(*cuboids)

    override val detail: Cuboid
        get() = (query as? AbstractQuery)?.detail ?: super.detail
    override val columnLevels: Int
        get() = columnLevelsOf(query)

    override fun levelClass(level: Int): KClass<out Any> = (query as? AbstractQuery)?.levelClass(level) ?: super.levelClass(level)

    override fun totals(levels: Int): (Group, Aggregation<Any?>) -> Any? = (query as? AbstractQuery)?.totals(levels) ?: super.totals(levels)

    override fun getValue(path: Group?, aggregation: Aggregation<Any?>): Any? {
        return query.getValue(path, aggregation)
    }

    override val dimensions: Dimensions?
        get() = query.dimensions

    override val cuboid: Cuboid?
        get() = query.cuboid

    override fun setDice(valuesSets: Set<Any?>) {
        query.setDice(valuesSets)
    }

    init {
        this.query = query
        query.addWeakQueryListener(queryListener)
    }
}