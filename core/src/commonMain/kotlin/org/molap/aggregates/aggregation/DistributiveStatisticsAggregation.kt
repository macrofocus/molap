/*
 * Copyright (c) 2019 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.aggregation


import org.molap.aggregates.cube.DistributiveStatistics
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.series.Series
import kotlin.reflect.KClass

/**
 * The [DistributiveStatistics] of a column in the group.
 *
 * @author Luc Girardin
 */
class DistributiveStatisticsAggregation(private val column: Series<Any?, Any?>) : AbstractAggregation<Any?>() {
    override val type: KClass<out Any>
        get() = DistributiveStatistics::class

    override fun compute(cuboid: Cuboid?, group: Group?): Any? {
        return cuboid!!.getDistributiveStatistics(group, column, null)
    }

    /** The statistics of the whole column. */
    val value: DistributiveStatistics
        get() = DistributiveStatistics(column)

    override fun toString(): String {
        return "DistributiveStatistics(" + column.name + ")"
    }
}