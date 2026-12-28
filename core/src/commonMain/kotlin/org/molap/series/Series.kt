/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.series

import kotlin.reflect.KClass

/**
 * Values by key, in the order of the keys, with a name, a type and statistics: a column or a row of a data frame.
 *
 * @author Luc Girardin
 */
interface Series<K, V> {
    /** The name of the series, null if it has none. */
    val name: Any?
    /** The class of the values. */
    val type: KClass<out Any>

    /** The value of the [key]. */
    operator fun get(key: K): V
    /** The key at the position [i], from 0. */
    fun getKey(i: Int): K
    /** The number of keys. */
    fun size(): Int
    /** The position of the [key], from 0. */
    fun getAddress(key: K): Int
    /** The keys, in order. */
    fun keys(): Iterable<K>?
//    fun <L> reindex(vararg keys: L): Series<L, V>?
    /** The number of values, those missing left out. */
    fun count(): Int?
    /** The sum of the numbers. */
    fun sum(): Double?
    /** The sum of the numbers divided by the number of values, null without any. */
    fun mean(): Double?
    /** The mean absolute deviation: the mean of the distances of the numbers to their mean, null without any. */
    fun meanAbsoluteDeviation(): Double?
    /** The median of the finite numbers, the mean of the two in the middle of an even number of them, null without any. */
    fun median(): Double?
    /** The least value. */
    fun min(): V
    /** The greatest value. */
    fun max(): V
    /** The number of distinct values, those missing left out. */
    fun countUnique(): Int?
    /** The key of the least value ([min]), the first of them if there are several, null without any. */
    fun indexMin(): K?
    /** The key of the greatest value ([max]), the first of them if there are several, null without any. */
    fun indexMax(): K?
//    fun head(count: Int): Series<K, V>?
//    fun tail(count: Int): Series<K, V>?
//    fun add(other: Series<K, V>?): Series<K, Double?>?
//    fun subtract(other: Series<K, V>?): Series<K, Double?>?
//    fun multiply(other: Series<K, V>?): Series<K, Double?>?
//    fun divide(other: Series<K, V>?): Series<K, Double?>?
//    fun pow(exponent: Double?): Series<K, Double?>?
    /** Prints the keys and values, a line each, then the name and the class. */
    fun print()
}
