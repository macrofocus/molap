/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.aggregates.aggregation.Aggregation
import org.molap.aggregates.cube.Dimensions
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.dataframe.DataFrame

/**
 * A question about a cube: aggregations of the groups of rows that share the values of some columns. The operations
 * (drill down and up, slice, dice, pivot, collapse, order) give a new query, and [asDataFrame] the result.
 *
 * @author Luc Girardin
 */
interface Query {
    /** The value of the [aggregation] for the group [path]. */
    fun getValue(path: Group?, aggregation: Aggregation<Any?>): Any?
    /** The columns that the rows are grouped by, from the outermost level to the innermost. */
    val dimensions: Dimensions?
    /** The aggregations computed for each group. */
    val aggregations: Array<Aggregation<Any?>>
    /** The groups, in the order of the result. */
    val groups: List<Any>?
    /** This query with more [columns] as levels below. */
    fun drillDown(vararg columns: Any?): Query
    /** This query without its innermost level. */
    fun drillUp(): Query
    /** This query with a single value of the innermost level, [value]. */
    fun slice(value: Any?): Query
    /** This query with the values of the innermost level that are in [valuesSets], null for all of them. */
    fun dice(valuesSets: Set<Any?>?): Query
    /**
     * This query with the innermost level as columns, one for each of the [values], with the [aggregation] in the
     * cells.
     */
    fun pivot(aggregation: Aggregation<Any?>?, values: Array<Any?>?): Query?
    /**
     * This query with the innermost level as columns, one for each of its values, with the [aggregation] in the cells.
     */
    fun pivot(aggregation: Aggregation<Any?>?): Query
    /** This query with the values of the innermost level gathered into a single one. */
    fun collapse(): Query
    /** This query with its groups in the order of the [aggregations]. */
    fun order(vararg aggregations: Aggregation<Any?>?): Query
    /** The same aggregations for the groups of other [cuboids]. */
    fun on(vararg cuboids: Cuboid): Query
    /** The cuboid that the groups are of. */
    val cuboid: Cuboid?
    /** Changes the values that this query itself keeps of the innermost level. */
    fun setDice(valuesSets: Set<Any?>)
    /**
     * The result as a data frame, a row per group and a column per aggregation, preceded by the columns of the levels
     * if [includeIndex].
     */
    fun asDataFrame(includeIndex: Boolean): DataFrame<*,*,*>?

    /**
     * Tells [listener] of every change of the query from now on.
     *
     * @param listener the QueryListener
     */
    fun addQueryListener(listener: QueryListener)

    /**
     * Tells [listener] of every change of the query for as long as something else refers to it: the query
     * alone does not keep it in memory.
     *
     * @param listener the QueryListener
     */
    fun addWeakQueryListener(listener: QueryListener)

    /**
     * Tells [listener] no more of the changes of the query.
     *
     * @param listener the QueryListener
     */
    fun removeQueryListener(listener: QueryListener)

    /**
     * Tells no listener any more of the changes of the query.
     */
    fun removeQueryListeners()
}