/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.platform.Kept
import org.molap.aggregates.aggregation.Aggregation
import org.molap.aggregates.cube.ArrayGroup
import org.molap.aggregates.cube.Dimensions
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cube.GroupFactory
import org.molap.aggregates.cuboid.Cuboid
import org.molap.aggregates.cuboid.DrilledCuboid
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import kotlin.reflect.KClass

/**
 * The groups of the [cuboids], one after the other. The columns are the levels of the first one, then those that the
 * others add, each in its order; a group is [Cuboid.ALL] in the columns that are not levels of its cuboid. A cuboid given
 * twice is there once.
 *
 * [drillDown] drills down each cuboid, by columns of the data frames of all of them that are a level of none: they are then
 * the last ones. [dice], [slice], [collapse] and [drillUp] change each cuboid, if the last column is the last level of all
 * of them; cuboids that become the same are there once. Otherwise these throw an IllegalStateException. [pivot] and
 * [setDice] throw an UnsupportedOperationException.
 *
 * @author Luc Girardin
 */
class CuboidsQuery(cuboids: Array<out Cuboid>?, vararg aggregations: Aggregation<Any?>) : AbstractQuery() {
    private val cuboids: Array<out Cuboid>?

    /** The columns that are before those that the cuboids add: of the query that this one is made from, if any. */
    private var firstColumns: List<Any?> = emptyList()
    override val aggregations: Array<Aggregation<Any?>>
    override val kept = Kept(changes) { groupsOfAll() }
    override val groups: List<Group>
        get() = kept.value
    override var dimensions: Dimensions? = null
        get() {
            // the data do not change the levels of a cuboid
            if (field == null) {
                val levels: MutableSet<Any?> = LinkedHashSet<Any?>()
                for (cuboid in cuboids!!) {
                    val d: Dimensions? = cuboid.dimensions
                    levels.addAll(d!!.path)
                }
                field = Dimensions.create(*(firstColumns.filter { it in levels } union levels).toTypedArray())
            }
            return field
        }
    private val dataFrameListener: DataFrameListener<Any?, Any?> = object : DataFrameListener<Any?, Any?> {
        override fun dataFrameChanged(event: DataFrameEvent<Any?, Any?>) {
            isDirty = true
            notifyQueryChanged()
        }
    }

    private fun groupsOfAll(): List<Group> {
        val columns: Array<out Any?> = dimensions!!.path
        val groups: MutableList<Group> = ArrayList<Group>()
        for (cuboid in cuboids!!) {
            // the level of each column in the cuboid
            val levels: List<Int?> = columns.map { cuboid.dimensions!!.getIndex(it) }
            for (group in cuboid.groups!!) {
                groups.add(CuboidGroup(cuboid, group, levels.map { if (it != null) group.getPath(it) else Cuboid.ALL }))
            }
        }
        return groups
    }

    override fun getValue(path: Group?, aggregation: Aggregation<Any?>): Any? {
        return aggregation.compute((path as CuboidGroup).cuboid, path.originalGroup)
    }

    override val cuboid: Cuboid?
        get() = null

    override fun levelClass(level: Int): KClass<out Any> {
        val column: Any? = dimensions!!.path[level]
        val classes: Set<KClass<out Any>> = cuboids!!.mapTo(HashSet()) { cuboid ->
            val own: Int? = cuboid.dimensions!!.getIndex(column)
            // Cuboid.ALL is not of the class of the column
            if (own == null || cuboid is DrilledCuboid && cuboid.isCollapsed(own)) Any::class else cuboid.cube!!.dataFrame.getColumnClass(column)
        }
        return classes.singleOrNull() ?: Any::class
    }

    override fun drillDown(vararg columns: Any?): Query {
        for (column in columns) {
            check(dimensions!!.getIndex(column) == null) { "The query on several cuboids cannot drill down by $column, which is already a level of some of them" }
            check(cuboids!!.all { column in it.cube!!.dataFrame.columnIndex }) { "The query on several cuboids cannot drill down by $column, which is not a column of the data frame of each of them" }
        }
        return changed(CuboidQuery.DrillDownOperation(*columns))
    }

    override fun drillUp(): Query {
        checkLastLevel("drill up")
        return changed(CuboidQuery.DrillUpOperation())
    }

    override fun slice(value: Any?): Query {
        checkLastLevel("slice")
        return changed(CuboidQuery.SliceOperation(value))
    }

    override fun dice(valuesSets: Set<Any?>?): Query {
        checkLastLevel("dice")
        return changed(CuboidQuery.DiceOperation(valuesSets))
    }

    override fun collapse(): Query {
        checkLastLevel("collapse")
        return changed(CuboidQuery.CollapseOperation())
    }

    /** That the last column is what the [operation] acts on in every cuboid. */
    private fun checkLastLevel(operation: String) {
        checkLevel(operation)
        val last: Any? = dimensions!!.last
        check(cuboids!!.all { it.dimensions!!.path.isNotEmpty() && it.dimensions!!.last == last }) {
            "The query on several cuboids cannot $operation: its last column, $last, is not the last level of all of them"
        }
    }

    /** The query on the cuboids that the [operation] makes of these, the columns in the order of this one. */
    private fun changed(operation: CuboidQuery.Operation): Query {
        val query = CuboidsQuery(cuboids!!.map { operation[it]!! }.toTypedArray(), *aggregations)
        query.firstColumns = dimensions!!.path.asList()
        return query
    }

    override fun pivot(aggregation: Aggregation<Any?>?): Query = pivot(aggregation, null)

    override fun pivot(aggregation: Aggregation<Any?>?, columns: Array<Any?>?): Query {
        throw UnsupportedOperationException("The query on several cuboids cannot pivot: a pivot has the rows and the columns of one cuboid")
    }

    override fun setDice(valuesSets: Set<Any?>) {
        throw UnsupportedOperationException("The query on several cuboids cannot set a dice: its cuboids are those given; dice(...) makes a query on others")
    }

    /**
     * The values of the parents of the groups, the first columns of these, each over the rows that its own cuboid has of
     * it: the same parent may have others in another cuboid.
     */
    override fun totals(levels: Int): (Group, Aggregation<Any?>) -> Any? {
        val columns = dimensions!!.path.size - levels
        val totals: MutableMap<Cuboid, (Group, Aggregation<Any?>) -> Any?> = HashMap()
        return { group, aggregation -> totals.getOrPut((group as CuboidGroup).cuboid) { totals(group.cuboid, columns) }(group, aggregation) }
    }

    /** The values of the parents of the groups of the [cuboid] in the first [columns]. */
    private fun totals(cuboid: Cuboid, columns: Int): (Group, Aggregation<Any?>) -> Any? {
        // the levels of the cuboid in the order of the columns, which may be another than its own
        val path = cuboid.dimensions!!.path
        val order: List<Int> = path.indices.sortedBy { dimensions!!.getIndex(path[it])!! }
        val above: List<Int> = order.filter { dimensions!!.getIndex(path[it])!! < columns }
        val ordered: Cuboid = if (order == path.indices.toList()) cuboid else (cuboid as DrilledCuboid).reordered(order)
        val totals = totalsOf(ordered, order.size - above.size)
        val root: Group = cuboid.cube!!.rootGroup!!
        return { group, aggregation ->
            val original: Group = (group as CuboidGroup).originalGroup
            totals(GroupFactory.create(root, *Array(above.size) { original.getPath(above[it]) }), aggregation)
        }
    }

    /**
     * The [originalGroup] of the [cuboid] in the columns of the query, or a parent of it, in the first of them. Told apart
     * from that of the same path in another cuboid, whose rows and values may be others.
     */
    private class CuboidGroup(val cuboid: Cuboid, val originalGroup: Group, path: List<Any?>) : ArrayGroup(*path.toTypedArray()) {
        override fun drillUp(): Group? {
            return if (pathLength > 0) CuboidGroup(cuboid, originalGroup, path!!.asList().subList(0, pathLength - 1)) else null
        }

        override fun equals(o: Any?): Boolean = super.equals(o) && (o !is CuboidGroup || cuboid === o.cuboid)
        override fun hashCode(): Int = super.hashCode()
    }

    init {
//        assert(cuboids != null)
        // twice the same group would be two rows of a data frame with one key
        this.cuboids = cuboids?.distinct()?.toTypedArray()
        this.aggregations = arrayOf(*aggregations)
        // told once of a change, however many the cuboids of a cube
        val dataFrames: MutableList<DataFrame<Any?, Any?, Any?>> = ArrayList()
        for (cuboid in cuboids.orEmpty()) {
            val dataFrame = cuboid.cube!!.dataFrame
            if (dataFrames.none { it === dataFrame }) {
                dataFrames.add(dataFrame)
                dataFrame.addWeakDataFrameListener(dataFrameListener)
            }
        }
    }
}