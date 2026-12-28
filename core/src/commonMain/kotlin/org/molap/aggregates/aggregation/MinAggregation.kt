/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.aggregation


import org.molap.aggregates.cube.DistributiveStatistics
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.series.Series
import kotlin.reflect.KClass

/**
 * The least number of a column in the group.
 *
 * @author Luc Girardin
 */
class MinAggregation(private val column: Series<Any?, Any?>) : AbstractAggregation<Any?>() {
    override val type: KClass<out Any>
        get() = column.type

    override fun compute(cuboid: Cuboid?, group: Group?): Any? {
        val distributiveStatistics = cuboid!!.getDistributiveStatistics(group, column, null)
        return distributiveStatistics!!.minimum
    }

    /** The least number of the whole column. */
    val value: Number?
        get() {
            val distributiveStatistics = DistributiveStatistics(column)
            return distributiveStatistics.minimum
        }

    override fun toString(): String {
        return "Min(" + column.name + ")"
    }
}