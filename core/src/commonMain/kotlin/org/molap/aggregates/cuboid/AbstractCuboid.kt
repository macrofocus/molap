/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cuboid

import org.molap.dataframe.AbstractDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DistinctValues
import org.molap.dataframe.columnSlice

import org.molap.platform.Changes
import org.molap.platform.Kept
import org.molap.platform.concurrentMap
import org.molap.aggregates.aggregation.AggregateSeriesFunction
import org.molap.aggregates.cube.Cube
import org.molap.aggregates.cube.DistributiveStatistics
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cube.UnivariateStatistics
import org.molap.series.Series

/**
 * The base of the cuboids: the statistics of the groups are computed when they are first asked for, and kept until the
 * data changes.
 *
 * @author Luc Girardin
 */
abstract class AbstractCuboid protected constructor(cube: Cube) : Cuboid {
    override val cube: Cube = cube
    internal val changes = Changes()

    /** Whether the data changed since what this cuboid keeps was made of them; set to true when they do. */
    override var isDirty: Boolean
        get() = statistics.isOutdated
        set(value) {
            if (value) changes.changed()
        }

    /** The statistics of the groups, each computed when first asked for. */
    private class Statistics {
        val distributive: MutableMap<GroupColumn, DistributiveStatistics?> = concurrentMap()
        val univariate: MutableMap<GroupColumn, UnivariateStatistics?> = concurrentMap()

        /** The aggregates of the groups, [NULL] for null: the map takes no null on the JVM. */
        val aggregates: MutableMap<GroupAggregation, Any> = concurrentMap()
        val distinct: MutableMap<GroupColumn, MutableSet<Any?>?> = concurrentMap()
    }

    private val statistics = Kept(changes) { Statistics() }

    /**
     * The addresses of the rows of the [group] in the data frame of the cube (its row positions), or null if the
     * cuboid only gives their keys ([getRows]): read at once by the cuboids drilled from this one and the statistics.
     */
    open fun rowAddresses(group: Group?): IntArray? = null

    /** Makes again what this cuboid keeps if the data changed; fails if this does (the data frame does not have the column). */
    protected open fun refresh() {}

    override fun getDistributiveStatistics(group: Group?, column: Series<Any?, Any?>, rowExcluder: DistributiveStatistics.RowFilter<Any?>?): DistributiveStatistics? {
//        assert(group != null)
//        assert(column != null)
        refresh()
        // The one of now: what is computed is of the data of before if it is replaced meanwhile
        val cache = statistics.value.distributive
        return if (group != null) {
            val key = GroupColumn(group, column, rowExcluder)
            if (!cache.containsKey(key)) {
                val child: Cuboid? = cube.getChildCuboid(this)
                val distributiveStatistics: DistributiveStatistics?
                if (child != null) {
                    distributiveStatistics = DistributiveStatistics()
                    for (childGroup in child.getGroupsStartingWith(group)!!) {
//                        assert(childGroup.startsWith(group))
                        val childDistributiveStatistics: DistributiveStatistics? = child.getDistributiveStatistics(childGroup, column, rowExcluder)
                        distributiveStatistics.add(childDistributiveStatistics!!)
                    }
                } else {
                    // the values read from the column of the data frame of the cube by address, without a lookup per row
                    val slice = if (rowExcluder == null) ((column as? AbstractDataFrame<*, *, *>.ColumnSeries)?.takeIf { it.dataFrame === cube.dataFrame }?.let { series ->
                        @Suppress("UNCHECKED_CAST")
                        (series.dataFrame as DataFrame<Any?, Any?, Any?>).columnSlice(series.column)
                    }) else null
                    val addresses = if (slice != null) rowAddresses(group) else null
                    if (slice != null && addresses != null) {
                        distributiveStatistics = DistributiveStatistics.of(slice, addresses)
                    } else {
                        val rows: Iterable<Any?>? = getRows(group)
                        if (rows != null) {
                            distributiveStatistics = DistributiveStatistics(column, rows, rowExcluder)
                        } else {
                            distributiveStatistics = null
                        }
                    }
                }
                cache[key] = distributiveStatistics
                return distributiveStatistics
            }
            cache[key]
        } else {
            null
        }
    }

    override fun getUnivariateStatistics(group: Group?, column: Series<Any?, Any?>?): UnivariateStatistics? {
//        assert(group != null)
//        assert(column != null)
        refresh()
        // The one of now: what is computed is of the data of before if it is replaced meanwhile
        val cache = statistics.value.univariate
        return if (group != null) {
            val key = GroupColumn(group, column, null)
            if (!cache.containsKey(key)) {
                val univariateStatistics: UnivariateStatistics?
                val rows: Iterable<Any?>? = getRows(group)
                if (rows != null) {
                    univariateStatistics = UnivariateStatistics(rows, column!!)
                } else {
                    univariateStatistics = null
                }
                cache[key] = univariateStatistics
                return univariateStatistics
            }
            cache[key]
        } else {
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T> getAggregate(group: Group?, func: AggregateSeriesFunction<T>?): T? {
//        assert(group != null)
//        assert(func != null)
        refresh()
        // The one of now: what is computed is of the data of before if it is replaced meanwhile
        val cache = statistics.value.aggregates
        return if (group != null) {
            val key = GroupAggregation(group, func)
            val cached: Any? = cache[key]
            if (cached == null) {
                val aggregate: T?
                val rows: Iterable<Any?>? = getRows(group)
                aggregate = if (rows != null) {
                    func!!.aggregate(this, rows)
                } else {
                    null
                }
                cache[key] = aggregate ?: NULL
                return aggregate
            }
            if (cached === NULL) null else cached as T
        } else {
            null
        }
    }

    override fun getDistinct(group: Group?, column: Series<Any?,Any?>): Set<Any?>? {
        refresh()
        // The one of now: what is computed is of the data of before if it is replaced meanwhile
        val cache = statistics.value.distinct
        return if (group != null) {
            val key = GroupColumn(group, column, null)
            if (!cache.containsKey(key)) {
                val child: Cuboid? = cube.getChildCuboid(this)
                // in the order of the rows (that of the groups of the child): FirstAggregation takes the first one
                val set: MutableSet<Any?>?
                val distinct = DistinctValues()
                if (child != null) {
                    set = distinct.values
                    for (childGroup in child.getGroupsStartingWith(group)!!) {
//                        assert(childGroup.startsWith(group))
                        val childSet: Set<Any?>? = child.getDistinct(childGroup, column)
                        for (value in childSet!!) distinct.add(value)
                    }
                } else {
                    val rows: Iterable<Any?>? = getRows(group)
                    if (rows != null) {
                        set = distinct.values
                        for (row in rows) {
                            distinct.add(column.get(row))
                        }
                    } else {
                        set = null
                    }
                }
                cache[key] = set
                return set
            }
            cache[key]
        } else {
            null
        }
    }

    private companion object {
        /** In the place of a null aggregate, once computed. */
        val NULL = Any()
    }

    private class GroupColumn(group: Group?, column: Series<*,*>?, rowFilter: DistributiveStatistics.RowFilter<*>?) {
        private val group: Group?
        private val column: Series<*,*>?
        private val rowFilter: DistributiveStatistics.RowFilter<*>?
        override fun equals(o: Any?): Boolean {
            if (this === o) return true
            if (o == null || this::class != o::class) return false
            val that = o as GroupColumn
            if (group != that.group) return false
            return if (column != that.column) false else !if (rowFilter != null) !rowFilter.equals(that.rowFilter) else that.rowFilter != null
        }

        override fun hashCode(): Int {
            var result: Int = group.hashCode()
            result = 31 * result + column.hashCode()
            result = 31 * result + if (rowFilter != null) rowFilter.hashCode() else 0
            return result
        }

        override fun toString(): String {
            return "GroupColumn{" +
                    "group=" + group +
                    "group=" + group.hashCode() +
                    ", column=" + column +
                    ", column=" + column.hashCode() +
                    '}'
        }

        init {
//            assert(group != null)
//            assert(column != null)
            this.group = group
            this.column = column
            this.rowFilter = rowFilter
        }
    }

    private class GroupAggregation(group: Group?, aggregateSeriesFunction: AggregateSeriesFunction<*>?) {
        private val group: Group?
        private val aggregateSeriesFunction: AggregateSeriesFunction<*>?
        override fun equals(o: Any?): Boolean {
            if (this === o) return true
            if (o == null || this::class != o::class) return false
            val that = o as GroupAggregation
            return if (group != that.group) false else !if (aggregateSeriesFunction != null) !aggregateSeriesFunction.equals(that.aggregateSeriesFunction) else that.aggregateSeriesFunction != null
        }

        override fun hashCode(): Int {
            var result: Int = group.hashCode()
            result = 31 * result + if (aggregateSeriesFunction != null) aggregateSeriesFunction.hashCode() else 0
            return result
        }

        override fun toString(): String {
            return "GroupColumn{" +
                    "group=" + group +
                    "group=" + group.hashCode() +
                    ", aggregateSeriesFunction=" + aggregateSeriesFunction +
                    ", aggregateSeriesFunction=" + aggregateSeriesFunction.hashCode() +
                    '}'
        }

        init {
//            assert(group != null)
//            assert(aggregateSeriesFunction != null)
            this.group = group
            this.aggregateSeriesFunction = aggregateSeriesFunction
        }
    }
}