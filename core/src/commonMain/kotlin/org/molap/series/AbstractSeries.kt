/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.series

import org.molap.aggregates.cube.UnivariateStatistics
import org.molap.collection.UniversalComparator
import org.molap.dataframe.groupKey
import kotlin.math.abs
import kotlin.math.sign

/**
 * The base of the series: their statistics, computed from their values.
 *
 * @author Luc Girardin
 */
abstract class AbstractSeries<K, V> : Series<K, V> {
//    override fun pow(exponent: Double?): Series<K, Double?>? {
//        val keys: MutableSet<K> = HashSet()
//        for (k in keys()!!) {
//            keys.add(k)
//        }
//        val array = keys.toArray() as Array<K>
//        val values = arrayOfNulls<Double>(keys.size())
//        for (i in array.indices) {
//            val k = array[i]
//            val v1: V? = get(k)
//            if (v1 is Number) {
//                values[i] = java.lang.Math.pow((v1 as Number).doubleValue(), exponent)
//            }
//        }
//        return IndexedSeries<K, Double>(name.toString() + "^" + exponent, values, array)
//    }
//
//    override fun divide(other: Series<K, V>?): Series<K, Double?>? {
//        val keys: MutableSet<K> = HashSet()
//        for (k in keys()!!) {
//            keys.add(k)
//        }
//        for (k in other!!.keys()!!) {
//            keys.add(k)
//        }
//        val array = keys.toArray() as Array<K>
//        val values = arrayOfNulls<Double>(keys.size())
//        for (i in array.indices) {
//            val k = array[i]
//            val v1: V? = get(k)
//            val v2 = other[k]
//            if (v1 is Number && v2 is Number) {
//                values[i] = (v1 as Number).doubleValue() / (v2 as Number).doubleValue()
//            }
//        }
//        return IndexedSeries<K, Double>(name.toString() + "/" + other.name, values, array)
//    }
//
//    override fun multiply(other: Series<K, V>?): Series<K, Double?>? {
//        val keys: MutableSet<K> = HashSet()
//        for (k in keys()!!) {
//            keys.add(k)
//        }
//        for (k in other!!.keys()!!) {
//            keys.add(k)
//        }
//        val array = keys.toArray() as Array<K>
//        val values = arrayOfNulls<Double>(keys.size())
//        for (i in array.indices) {
//            val k = array[i]
//            val v1: V? = get(k)
//            val v2 = other[k]
//            if (v1 is Number && v2 is Number) {
//                values[i] = (v1 as Number).doubleValue() * (v2 as Number).doubleValue()
//            }
//        }
//        return IndexedSeries<K, Double>(name.toString() + "*" + other.name, values, array)
//    }
//
//    override fun subtract(other: Series<K, V>?): Series<K, Double?>? {
//        val keys: MutableSet<K> = HashSet()
//        for (k in keys()!!) {
//            keys.add(k)
//        }
//        for (k in other!!.keys()!!) {
//            keys.add(k)
//        }
//        val array = keys.toArray() as Array<K>
//        val values = arrayOfNulls<Double>(keys.size())
//        for (i in array.indices) {
//            val k = array[i]
//            val v1: V? = get(k)
//            val v2 = other[k]
//            if (v1 is Number && v2 is Number) {
//                values[i] = (v1 as Number).doubleValue() - (v2 as Number).doubleValue()
//            }
//        }
//        return IndexedSeries<K, Double>(name.toString() + "-" + other.name, values, array)
//    }
//
//    override fun add(other: Series<K, V>?): Series<K, Double?>? {
//        val keys: MutableSet<K> = HashSet()
//        for (k in keys()!!) {
//            keys.add(k)
//        }
//        for (k in other!!.keys()!!) {
//            keys.add(k)
//        }
//        val array = keys.toArray() as Array<K>
//        val values = arrayOfNulls<Double>(keys.size())
//        for (i in array.indices) {
//            val k = array[i]
//            val v1: V? = get(k)
//            val v2: V? = other[k]
//            if (v1 is Number && v2 is Number) {
//                values[i] = (v1 as Number).doubleValue() + (v2 as Number).doubleValue()
//            } else if (v1 is Number && v2 == null) {
//                values[i] = (v1 as Number).doubleValue()
//            } else if (v2 is Number && v1 == null) {
//                values[i] = (v2 as Number).doubleValue()
//            }
//        }
//        return IndexedSeries<K, Double>(name.toString() + "+" + other.name, values, array)
//    }

    override fun indexMax(): K? = extreme(1)?.first

    override fun indexMin(): K? = extreme(-1)?.first

    override fun countUnique(): Int? = keys()!!.mapNotNullTo(HashSet<Any>()) { groupKey(get(it)) }.size

    @Suppress("UNCHECKED_CAST")
    override fun max(): V = extreme(1)?.second as V

    @Suppress("UNCHECKED_CAST")
    override fun min(): V = extreme(-1)?.second as V

    /**
     * The largest of the values that have an order, or the smallest for a [sign] of -1, with its key, the first one of equal
     * values; null if there is none: those of several classes (numbers and texts, an Int and a Long) in the order of
     * [UniversalComparator]. A NaN only if there is no other.
     */
    private fun extreme(sign: Int): Pair<K, V>? {
        val comparator = UniversalComparator()
        fun compare(a: Any, b: Any): Int = if (a is Double && b is Double) a.compareTo(b) else comparator.compare(a, b)
        fun isNaN(value: Any): Boolean = value is Number && value.toDouble().isNaN()
        var key: K? = null
        var extreme: V? = null
        for (k in keys()!!) {
            val value: V? = get(k)
            if (value != null && value is Comparable<*>) {
                val best = extreme
                if (best == null || (if (isNaN(value) || isNaN(best)) !isNaN(value) else compare(value, best).sign * sign > 0)) {
                    key = k
                    extreme = value
                }
            }
        }
        @Suppress("UNCHECKED_CAST")
        return if (extreme == null) null else Pair(key as K, extreme)
    }

    override fun median(): Double? =
        UnivariateStatistics(keys()!!.asSequence().map { get(it) }.asIterable()).median?.toDouble()

    override fun meanAbsoluteDeviation(): Double? {
        val numbers = keys()!!.mapNotNull { (get(it) as? Number)?.toDouble() }
        if (numbers.isEmpty()) return null
        val mean = numbers.sum() / numbers.size
        return numbers.sumOf { abs(it - mean) } / numbers.size
    }

    override fun mean(): Double? {
        val count = count()
        return if (count != null && count > 0) {
            sum()!! / count
        } else {
            null
        }
    }

    override fun count(): Int? {
        var count = 0
        for (k in keys()!!) {
            val value: V? = get(k)
            if (value != null) {
                count++
            }
        }
        return count
    }

    override fun sum(): Double? {
        var sum = 0.0
        for (k in keys()!!) {
            val value: V? = get(k)
            if (value != null && value is Number) {
                sum += (value as Number).toDouble()
            }
        }
        return sum
    }

    override fun print() {
        for (k in keys()!!) {
            val value: V? = get(k)
            println(k.toString() + "\t" + value)
        }
        println("Name: $name, type: $type")
    }

    override fun toString(): String {
        return if (name != null) {
            name.toString()
        } else {
            super.toString()
        }
    }

//    override fun equals(o: Any?): Boolean {
//        if (this === o) return true
//        if (o !is Series<*, *>) return false
//        return name == o.name
//    }

    //    @Override
//    fun identitcal(o: Series<*, *>): Boolean {
//        if (this === o) return true
//        if (o !is Series<*, *>) return false
//        if (name != o.name) return false
//        if (!type!!.equals(o.type)) return false
//        val iterator1: Iterator = keys()!!.iterator()
//        val iterator2: Iterator = o.keys()!!.iterator()
//        while (iterator1.hasNext()) {
//            if (!iterator2.hasNext()) {
//                return false
//            }
//            val o1: Any = iterator1.next()
//            val o2: Any = iterator2.next()
//            if (!Objects.equals(o1, o2)) {
//                return false
//            }
//        }
//        return !iterator2.hasNext()
//    }

//    override fun hashCode(): Int {
////        assert(name != null) { javaClass }
//        return name.hashCode()
//    }
}
