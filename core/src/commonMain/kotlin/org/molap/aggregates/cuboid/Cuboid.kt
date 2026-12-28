/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cuboid

import org.molap.aggregates.aggregation.AggregateSeriesFunction
import org.molap.aggregates.cube.*
import org.molap.series.Series

/**
 * The rows of a [Cube] grouped by some of its columns: the groups, the rows of each and their statistics, and the
 * operations that give other cuboids (drill down and up, slice, dice and collapse).
 *
 * @author Luc Girardin
 */
interface Cuboid {
    /** The cube that this is a cuboid of. */
    val cube: Cube?
    /** The columns that the rows are grouped by, from the outermost level to the innermost. */
    val dimensions: Dimensions?
    /** The groups, in the order in which their first row comes. */
    val groups: Iterable<Group>?
    /** The groups of this cuboid that are below the [group], one of the cuboid one level up. */
    fun getGroupsStartingWith(group: Group?): Iterable<Group?>?
    /** The number of groups that [getGroupsStartingWith] gives. */
    fun getGroupsStartingWithCount(group: Group?): Int
    /** The number of groups. */
    val groupsCount: Int
    /** The distinct values of the innermost level. */
    val values: Set<Any?>?
    /**
     * Whether the data changed since the groups and their statistics were computed: they are computed again when next
     * read.
     */
    var isDirty: Boolean
    /**
     * The count, sum, minimum and maximum of the [column] in the rows of the [group], those that the [rowExcluder]
     * accepts if there is one.
     */
    fun getDistributiveStatistics(
        group: Group?,
        column: Series<Any?,Any?>,
        rowExcluder: DistributiveStatistics.RowFilter<Any?>?
    ): DistributiveStatistics?

    /** The median, percentiles and other statistics of the [column] in the rows of the [group]. */
    fun getUnivariateStatistics(group: Group?, column: Series<Any?,Any?>?): UnivariateStatistics?
    /** What [func] computes of the rows of the [group], kept until the data changes. */
    fun <T> getAggregate(group: Group?, func: AggregateSeriesFunction<T>?): T?
    /** The distinct values of the [column] in the rows of the [group]. */
    fun getDistinct(group: Group?, column: Series<Any?,Any?>): Set<Any?>?
    /** The rows of the [group], by their keys in the data frame of the cube. */
    fun getRows(group: Group?): Iterable<Any?>?

    /**
     * Add one level to the group by.
     *
     * @param columns the levels to add
     * @return
     */
    fun drillDown(vararg columns: Any?): Cuboid?

    /**
     * Remove the last level from the group by.
     *
     * @return
     */
    fun drillUp(): Cuboid?

    /**
     * Filter on a single single values.
     *
     * @param value
     * @return
     */
    fun slice(value: Any?): Cuboid?

    /**
     * Filter on multiple values.
     *
     * @param valuesSets the values to keep, null for all of them (without the filter there was)
     * @return
     */
    fun dice(valuesSets: Set<Any?>?): Cuboid?
    /** Gathers the values of the innermost level into a single one, [ALL]. */
    fun collapse(): Cuboid?

    companion object {
        /** The value of a level that is collapsed. */
        val ALL: Any = object : Any() {
            override fun toString(): String {
                return "(all)"
            }
        }
    }
}