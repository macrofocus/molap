/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.platform.Kept
import org.molap.aggregates.aggregation.AbstractAggregation
import org.molap.aggregates.aggregation.Aggregation
import org.molap.aggregates.cube.Dimensions
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.aggregates.cuboid.DrilledCuboid
import org.molap.platform.concurrentMap
import org.molap.exporter.DelimitedDataFrameWriter
import org.molap.subset.elementsOf
import kotlin.reflect.KClass

/**
 * The groups of a query one level up as rows, the values of its last level as columns: those given, or all those that the
 * query has, sorted. They have the names of the values; that of the missing value, null, is changed ("null (2)") if a text
 * "null" is there too, as a data frame has one column of a name. In a data frame, the levels of the rows keep their names,
 * and an item with the name of one is changed too ("shop (2)", [QueryDataFrame]).
 *
 * The queries made from a pivot are pivots of the same level, changed in the levels of the rows, as if this had been done
 * before the pivot: [dice], [slice] and [collapse] act on the last level of the rows, [drillUp] takes it off, [drillDown]
 * adds levels below it. Unless they were given, the columns are then those of the rows left. [setDice] is a [dice] of
 * this pivot itself. If the rows have no level, all but [drillDown] throw an IllegalStateException. [on] throws an
 * UnsupportedOperationException: other cuboids do not have the columns.
 *
 * A pivot of a pivot has the last level of the rows of that one as columns, and its values are over the rows of the data
 * that it has: those that the dice of its columns leaves out do not count.
 *
 * @author Luc Girardin
 */
class PivotQuery : AbstractQuery {
    private val query: Query

    /** What is done to the levels of the rows of the pivot [query], whose columns this one has, if made from it by [ofRows]. */
    private val operation: CuboidQuery.Operation?

    /** The dice of the last level of the rows, if set ([setDice]). */
    private var rowsDice: Set<Any?>? = null

    /**
     * The result of the pivot, computed at once: the cuboids, the groups of the rows and an aggregation for each
     * column.
     */
    internal class Pivoted(
        /**
         * The cuboid of the query, with the dice of the rows: the level of the columns is below those of the rows and, if the
         * query is a pivot, the levels of its columns below that one.
         */
        val below: Cuboid,
        val cuboid: Cuboid,
        val groups: List<Group>,
        val aggregations: Array<Aggregation<Any?>>,
        columnLevels: Int,
    ) {
        /** The totals of the rows: by the first thread done, none waits for another (see [Kept]). */
        val totals: Totals by lazy(LazyThreadSafetyMode.PUBLICATION) { Totals(below as DrilledCuboid, columnLevels, 0) }
    }

    override val kept = Kept(changes) { pivoted() }
    override val cuboid: Cuboid
        get() = kept.value.cuboid
    private val aggregation: Aggregation<Any?>
    override val aggregations: Array<Aggregation<Any?>>
        get() = kept.value.aggregations
    private val columns: Array<Any?>?
    override val groups: List<Group>
        get() = kept.value.groups
    /** Follows the query that this one is made from. */
    val queryListener: QueryListener = object : QueryListener {
        override fun queryChanged() {
            isDirty = true
            notifyQueryChanged()
        }
    }

    constructor(query: Query, aggregation: Aggregation<Any?>) {
        this.query = query
        operation = null
        columnLevels = columnLevelsOf(query) + 1
        this.aggregation = aggregation
        columns = null
        query.addWeakQueryListener(queryListener)
    }

    constructor(query: Query, aggregation: Aggregation<Any?>, columns: Array<Any?>?) {
        this.query = query
        operation = null
        columnLevels = columnLevelsOf(query) + 1
        this.aggregation = aggregation
        this.columns = columns
        query.addWeakQueryListener(queryListener)
    }

    private constructor(pivot: PivotQuery, operation: CuboidQuery.Operation) {
        query = pivot
        this.operation = operation
        columnLevels = pivot.columnLevels
        aggregation = pivot.aggregation
        columns = pivot.columns
        pivot.addWeakQueryListener(queryListener)
    }

    override val detail: Cuboid
        get() = kept.value.below

    override val columnLevels: Int

    private fun pivoted(): Pivoted {
        val dice = rowsDice
        val levels = columnLevels
        var below: Cuboid = (query as? AbstractQuery)?.detail ?: query.cuboid!!
        // of the levels of the rows only: the dices of those of the columns stay
        if (operation != null) below = (below as DrilledCuboid).changeAbove(levels) { operation[it] }
        if (dice != null) below = (below as DrilledCuboid).changeAbove(levels) { it.dice(dice) }
        val items: Cuboid = below.above(levels - 1)
        val cuboid: Cuboid = items.drillUp()!!
        val groups: MutableList<Group> = ArrayList<Group>()
        for (group in cuboid.groups!!) {
            groups.add(group)
        }
        val values: Array<Any?>
        if (columns != null) {
            values = columns
        } else {
            val v: Set<Any?>? = items.values
            values = v!!.toTypedArray()
            values.sortWith { a, b ->
                when {
                    a == null || b == null -> if (a != null) -1 else if (b != null) 1 else 0
                    @Suppress("UNCHECKED_CAST")
                    a is Comparable<*> && b is Comparable<*> -> (a as Comparable<Any?>).compareTo(b)
                    // Without an order, an array or a list: by the text that shows it
                    else -> DelimitedDataFrameWriter.valueToString(a).compareTo(DelimitedDataFrameWriter.valueToString(b))
                }
            }
        }
        val aggregations: Array<Aggregation<Any?>?> = arrayOfNulls<Aggregation<Any?>>(values.size)
        for (i in values.indices) {
            val o = values[i]
            aggregations[i] = PivotAggregation(items.dimensions!!.last, o, if (o == null) nameOfNull(values) else null, aggregation)
        }
        return Pivoted(below, cuboid, groups, aggregations.requireNoNulls(), levels)
    }

    /** The name of the column of the missing value: null, numbered if another of the [values] has that name. */
    private fun nameOfNull(values: Array<Any?>): String {
        val names: Set<String> = values.mapNotNullTo(HashSet()) { it?.toString() }
        var name = "null"
        var i = 2
        while (name in names) name = "null (${i++})"
        return name
    }

    /**
     * The value in the row [path] of a column of a pivot, or of any other aggregation, computed over all the items of
     * the row: those the dice of the query leaves, whether they have a column or not.
     */
    override fun getValue(path: Group?, aggregation: Aggregation<Any?>): Any? {
        val pivoted = kept.value
        if (aggregation is PivotAggregation && columnLevels == 1) {
            return aggregation.compute(pivoted.below, path)
        }
        val totals: Totals = pivoted.totals
        return aggregation.compute(totals, path?.let { totals.group(it) })
    }

    override fun totals(levels: Int): (Group, Aggregation<Any?>) -> Any? {
        val totals = Totals(kept.value.below as DrilledCuboid, columnLevels, levels)
        return { group, aggregation -> aggregation.compute(totals, totals.group(group)) }
    }

    override fun drillDown(vararg columns: Any?): Query = ofRows(CuboidQuery.DrillDownOperation(*columns))

    override fun drillUp(): Query {
        checkRows()
        return ofRows(CuboidQuery.DrillUpOperation())
    }

    override fun slice(value: Any?): Query {
        checkRows()
        return ofRows(CuboidQuery.SliceOperation(value))
    }

    override fun dice(valuesSets: Set<Any?>?): Query {
        checkRows()
        return ofRows(CuboidQuery.DiceOperation(valuesSets))
    }

    override fun collapse(): Query {
        checkRows()
        return ofRows(CuboidQuery.CollapseOperation())
    }

    override fun on(vararg cuboids: Cuboid): Query {
        throw UnsupportedOperationException("The columns of a pivot are not in other cuboids")
    }

    /** The pivot of the same columns whose rows have the levels that the [operation] makes of those of this one. */
    private fun ofRows(operation: CuboidQuery.Operation): Query = PivotQuery(this, operation)

    private fun checkRows() {
        check(dimensions!!.path.isNotEmpty()) { "The rows of the pivot have no level to dice, slice, collapse or drill up" }
    }

    override val dimensions: Dimensions?
        get() = if (operation == null) query.dimensions!!.drillUp() else cuboid.dimensions

    override fun setDice(valuesSets: Set<Any?>) {
        checkRows()
        rowsDice = valuesSets
        isDirty = true
        notifyQueryChanged()
    }

    /**
     * The totals of the rows of a pivot, or of the groups [levels] levels above them, over the rows of the data that the
     * pivot has: those of the cuboid there or, if dices below leave some of its rows out, of the cuboid of the [columns]
     * with its last levels, the [columnLevels] of the pivot, collapsed.
     */
    internal class Totals private constructor(
        private val columnLevels: Int,
        private val levels: Int,
        private val columns: DrilledCuboid,
        private val above: Cuboid?,
    ) : Cuboid by above ?: columns.collapsed(columnLevels) {
        /** Of the pivot of the cuboid [below]: the parents have its columns too, with the levels between collapsed. */
        constructor(below: DrilledCuboid, columnLevels: Int, levels: Int) : this(
            columnLevels,
            levels,
            if (levels == 0) below else below.collapsed(levels, kept = columnLevels),
            if (below.isDiced(levels + columnLevels)) null else below.above(levels + columnLevels),
        )

        /** Those of the rows of the pivot that this one is made from, if any: the values of the columns. */
        private val pivoted: Totals? by lazy(LazyThreadSafetyMode.PUBLICATION) { if (columnLevels > 1) Totals(columns, columnLevels - 1, 0) else null }

        /** The group in this cuboid of a [row], or of a parent of rows. */
        fun group(row: Group): Group = if (above != null) row else row.collapsed(levels + columnLevels)

        /** Those with the first levels below the rows collapsed, as many as the key says: for the columns of a pivot further below. */
        private val further: MutableMap<Int, Totals> = concurrentMap()

        /**
         * The value of the [aggregation] in the column of the item [value] of the [level], for a [group] of this cuboid: over
         * all the items of the levels between the rows and this one, if it is not the first below them (a column of a pivot
         * that this one is made from).
         */
        fun compute(aggregation: Aggregation<out Any?>, group: Group, level: Any?, value: Any?): Any? {
            val row = if (above != null) group.collapsed(levels) else group.above(columnLevels)
            val path = columns.dimensions.path
            val between = path.lastIndexOf(level) - (path.size - columnLevels)
            if (between > 0) {
                val left = columnLevels - between
                val totals = further.getOrPut(between) { Totals(columns.collapsed(between, kept = left), left, 0) }
                return totals.compute(aggregation, totals.group(row.collapsed(between)), level, value)
            }
            val column = row.drillDown(value)
            val pivoted = pivoted ?: return aggregation.compute(columns, column)
            return aggregation.compute(pivoted, pivoted.group(column))
        }
    }

    /** The [aggregation] in the column of the item [value] of the [level], the column of the data frame that the pivot is of. */
    private class PivotAggregation(private val level: Any?, private val value: Any?, private val title: String?, aggregation: Aggregation<out Any?>) : AbstractAggregation<Any?>() {
        private val aggregation: Aggregation<out Any?>
        override val type: KClass<out Any>
            get() = aggregation.type

        override fun compute(cuboid: Cuboid?, group: Group?): Any? {
            return if (group != null) {
                if (cuboid is Totals) {
                    // combined with other aggregations: beside the total of the row, not below it
                    cuboid.compute(aggregation, group, level, value)
                } else {
                    val g: Group = group.drillDown(value)
                    aggregation.compute(cuboid, g)
                }
            } else {
                null
            }
        }

        override fun toString(): String {
            // An array by its elements
            return title ?: if (value != null && (value is ByteArray || elementsOf(value) != null)) DelimitedDataFrameWriter.valueToString(value) else value.toString()
        }

        init {
            this.aggregation = aggregation
        }
    }
}