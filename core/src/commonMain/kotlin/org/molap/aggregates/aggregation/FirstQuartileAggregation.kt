/*
 * Copyright (c) 2017 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.aggregation


import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.series.Series
import kotlin.reflect.KClass

/**
 * The first quartile (25th percentile) of a column in the group.
 *
 * @author Luc Girardin
 */
class FirstQuartileAggregation(private val column: Series<Any?, Any?>) : AbstractAggregation<Any?>() {
    override val type: KClass<out Any>
        get() = Number::class

    override fun compute(cuboid: Cuboid?, group: Group?): Any? {
        val univariateStatistics = cuboid!!.getUnivariateStatistics(group, column)
        return univariateStatistics?.getPercentile(25.0)
    }

    override fun toString(): String {
        return "Q1(" + column.name + ")"
    }
}