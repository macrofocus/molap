/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.aggregation


import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.series.Series
import kotlin.reflect.KClass

/**
 * The first of the distinct values of a column in the group.
 *
 * @author Luc Girardin
 */
class FirstAggregation(private val column: Series<Any?, Any?>) : AbstractAggregation<Any?>() {
    override val type: KClass<out Any>
        get() = column.type

    override fun compute(cuboid: Cuboid?, group: Group?): Any? {
        val distinct: Set<Any?>? = cuboid!!.getDistinct(group, column)
        return if (distinct != null && !distinct.isEmpty()) {
            distinct.iterator().next()
        } else {
            null
        }
    }

    override fun toString(): String {
        return "First(" + column.name + ")"
    }
}