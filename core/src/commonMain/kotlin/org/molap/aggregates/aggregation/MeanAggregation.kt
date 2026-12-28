/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.aggregation


import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.series.Series
import kotlin.reflect.KClass

/**
 * The mean of a column in the group, null if it has no value.
 *
 * @author Luc Girardin
 */
class MeanAggregation(private val column: Series<Any?, Any?>) : AbstractAggregation<Any?>() {
    override val type: KClass<out Any>
        get() = Double::class

    override fun compute(cuboid: Cuboid?, group: Group?): Any? {
        val distributiveStatistics = cuboid!!.getDistributiveStatistics(group, column, null)
        return if (distributiveStatistics!!.count > 0) {
            distributiveStatistics.sum!! / distributiveStatistics.count
        } else {
            null
        }
    }

    override fun toString(): String {
        return "Mean(" + column.name + ")"
    }
}