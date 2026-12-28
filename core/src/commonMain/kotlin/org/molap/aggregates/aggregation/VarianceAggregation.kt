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
 * The variance (of the population) of a column in the group; with a second column, the sum of squares is divided by the
 * number of values of that one.
 *
 * @author Luc Girardin
 */
class VarianceAggregation : AbstractAggregation<Any?> {
    private val column: Series<Any?, Any?>
    private val population: Series<Any?, Any?>?

    constructor(column: Series<Any?, Any?>) {
        this.column = column
        population = null
    }

    constructor(column: Series<Any?, Any?>, population: Series<Any?, Any?>?) {
        this.column = column
        this.population = population
    }

    override val type: KClass<out Any>
        get() = Double::class

    override fun compute(cuboid: Cuboid?, group: Group?): Any? {
        val d = cuboid!!.getDistributiveStatistics(group, column, null)
        return if (population != null) {
            val p = cuboid.getDistributiveStatistics(group, population, null)
            d!!.uncorrectedSumOfSquares!! / p!!.count - d.mean!! * d.mean!!
        } else {
            d!!.variance
        }
    }

    override fun toString(): String {
        return "Variance(" + column.name + ")"
    }
}