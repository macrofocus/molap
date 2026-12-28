/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.aggregation

import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import kotlin.reflect.KClass

/**
 * A value computed for each group of a [Cuboid], such as a sum, a mean or a count: what a query has as its columns.
 *
 * @author Luc Girardin
 */
interface Aggregation<T> {
    /** The same aggregation under another [name], that of its column in the result. */
    fun `as`(name: String?): Aggregation<*>?
    /** The name of the aggregation, that of its column in the result. */
    val name: String?
    /** The class of the values computed. */
    val type: KClass<out Any>
    /** The value for a [group] of a [cuboid]. */
    fun compute(cuboid: Cuboid?, group: Group?): T?

    /**
     * Creates a new aggregation method that adds the value of the specified aggregation to this aggregation.
     *
     * @param aggregation the aggregation method whose value is to add
     *
     * @return a new aggregation method
     */
    fun add(aggregation: Aggregation<T>): Aggregation<Double>

    /**
     * Creates a new aggregation method that subtracts the value of the specified aggregation to this aggregation.
     *
     * @param aggregation the aggregation method whose value is to subtract
     *
     * @return a new aggregation method
     */
    fun substract(aggregation: Aggregation<T>): Aggregation<Double>

    /**
     * Creates a new aggregation method that multiplies the value of the specified aggregation to this aggregation.
     *
     * @param aggregation the aggregation method whose value is to multiply
     *
     * @return a new aggregation method
     */
    fun multiply(aggregation: Aggregation<T>): Aggregation<Double>

    /**
     * Creates a new aggregation method that divides the value of the specified aggregation to this aggregation.
     *
     * @param aggregation the aggregation method whose value is to divide
     *
     * @return a new aggregation method
     */
    fun divide(aggregation: Aggregation<T>): Aggregation<Double>

    /**
     * Creates a new aggregation method that returns the minimum the specified aggregation to this aggregation.
     *
     * @param aggregation the aggregation method whose value is to minimize
     *
     * @return a new aggregation method
     */
    fun min(aggregation: Aggregation<T>): Aggregation<Double>

    /**
     * Creates a new aggregation method that returns the maximum the specified aggregation to this aggregation.
     *
     * @param aggregation the aggregation method whose value is to maximize
     *
     * @return a new aggregation method
     */
    fun max(aggregation: Aggregation<T>): Aggregation<Double>
}