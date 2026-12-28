/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates

import org.molap.aggregates.aggregation.Aggregation
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.dataframe.DataFrame

/**
 * A data frame specialized for aggregating values. For obtaining an instance of such an interface,
 * see [org.molap.dataframe.DataFrame.aggregate].
 *
 * @param C the original type of columns
 * @author Luc Girardin
 */
interface AggregateDataFrame<C> : DataFrame<Group?, String?, Any?> {
    /**
     * Returns the cuboid used to aggregate the values.
     *
     * @return the cuboid
     */
    val cuboid: Cuboid?

    /**
     * Returns a new data frame that group the rows by values of the specified columns.
     *
     * @param columns the columns
     * @return a new data frame aggregating the values according to the new criteria
     */
    fun drillDown(vararg columns: C): AggregateDataFrame<C>

    /**
     * Returns a new data frame with the last group by level removed, i.e. one level up.
     *
     * @return a new data frame aggregating the values according to the new criteria
     */
    fun drillUp(): AggregateDataFrame<C>
    /** Keeps a single value of the innermost level, [value]. */
    fun slice(value: Any?): AggregateDataFrame<C>
    /** Keeps the values of the innermost level that are in [valuesSets], null for all of them. */
    fun dice(valuesSets: Set<Any?>?): AggregateDataFrame<C>
    /** Gathers the values of the innermost level into a single one. */
    fun collapse(): AggregateDataFrame<C>

    /**
     * Returns a new data frame that change the order of the groups according to the
     * specified aggregation methods.
     *
     * @param aggregations the aggregation methods, of this data frame or not; all those of this data frame if none
     * @return a new data frame
     */
    fun order(vararg aggregations: Aggregation<Any?>?): AggregateDataFrame<C>

    /**
     * Returns a new data frame that pivot the specified aggregation method into column values.
     * The data frames made from it keep the columns: they are drilled down or up, diced, sliced or collapsed in the levels
     * of the rows.
     *
     * @param aggregation the aggregation to pivot
     * @return a new data frame
     */
    fun pivot(aggregation: Aggregation<Any?>?): AggregateDataFrame<C>

    /**
     * Combine the values from multiple cuboids into that data frame.
     * It can be drilled down by columns that none of them has and, if its last column is the last level of all of them, drilled
     * up, diced, sliced or collapsed; it cannot be pivoted.
     *
     * @param cuboids the cuboids
     * @return a new data frame
     */
    fun on(vararg cuboids: Cuboid): AggregateDataFrame<C>
}