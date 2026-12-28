/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.aggregation


import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.series.Series
import kotlin.reflect.KClass

/**
 * The median of a column in the group.
 *
 * @author Luc Girardin
 */
class MedianAggregation(private val column: Series<Any?, Any?>) : AbstractAggregation<Any?>() {
    override val type: KClass<out Any>
        get() = Number::class

    override fun compute(cuboid: Cuboid?, group: Group?): Any? {
        val univariateStatistics = cuboid!!.getUnivariateStatistics(group, column)
        return univariateStatistics?.median
    }

    override fun toString(): String {
        return "Median(" + column.name + ")"
    }
}