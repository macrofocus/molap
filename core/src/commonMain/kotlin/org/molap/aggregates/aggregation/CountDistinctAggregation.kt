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
 * The number of distinct values of a column in the group, null not counted.
 *
 * @author Luc Girardin
 */
class CountDistinctAggregation(private val column: Series<Any?, Any?>) : AbstractAggregation<Any?>() {
    override val type: KClass<out Any>
        get() = Int::class

    override fun compute(cuboid: Cuboid?, group: Group?): Any? {
        val distinct: Set<Any?>? = cuboid!!.getDistinct(group, column)
        return if (distinct != null) {
            if (distinct.contains(null)) distinct.size - 1 else distinct.size
        } else {
            null
        }
    }

    override fun toString(): String {
        return "CountDistinct(" + column.name + ")"
    }
}