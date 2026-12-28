/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.aggregation

import org.molap.aggregates.cube.Group
import org.molap.aggregates.cube.UnivariateStatistics
import org.molap.aggregates.cuboid.Cuboid
import org.molap.series.Series
import kotlin.reflect.KClass

/**
 * The [UnivariateStatistics] of a column in the group.
 *
 * @author Luc Girardin
 */
class UnivariateStatisticsAggregation(column: Series<Any?,Any?>?) : AbstractAggregation<UnivariateStatistics>() {
    private val column: Series<Any?,Any?>?
    override val type: KClass<out Any>
        get() = UnivariateStatistics::class

    override fun compute(cuboid: Cuboid?, group: Group?): UnivariateStatistics? {
        return cuboid!!.getUnivariateStatistics(group, column)
    }

    override fun toString(): String {
        return "UnivariateStatistics(" + column!!.name.toString() + ")"
    }

    init {
        this.column = column
    }
}