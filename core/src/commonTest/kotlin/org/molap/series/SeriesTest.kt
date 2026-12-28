/*
 * Copyright (c) 2020 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.series

import org.molap.index.DefaultUniqueIndex
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class SeriesTest {
    @Test
    fun simple() {
        val s1:Series<Int,Int> = DefaultSeries(arrayOf(1, 2, 3, 4, 5), "Test")
        val s2:Series<Int,Int> = DefaultSeries(arrayOf(1, 2, 3, 4, 5), "Test")

//        assertEquals(s1, s2)
    }

    @Test
    fun seriesOfInteger() {
        val s1:ImmutableSeries<Int> = seriesOf("Test", 1, 2, 3, 4, 5)
        assertEquals(Int::class, s1.type)

//        assertEquals(s1, s2)
    }

    @Test
    fun seriesOfDouble() {
        val s1 = seriesOf("Test", 1.0, 2.0, 3.0, 4.0, 5.0)
        assertEquals<KClass<*>>(Double::class, s1.type)

//        assertEquals(s1, s2)
    }

//    @Test
//    fun seriesOfNullableDouble() {
//        val s1 = seriesOf("Test", 1.0, 2.0, 3.0, 4.0, null)
//        assertEquals(Any::class, s1.type)
//
//        assertEquals(s1, s2)
//    }

    @Test
    fun seriesOfMixed() {
        val s1 = seriesOf("Test", 1, 2, 3.0, 4.0, "5.0")
        assertEquals(Any::class, s1.type)

//        assertEquals(s1, s2)
    }

    @Test
    fun median() {
        assertEquals(3.0, seriesOf("Test", 5, 1, 3).median())
        // Between the two in the middle, also of integers
        assertEquals(2.5, seriesOf("Test", 4, 1, 3, 2).median())
        assertEquals(2.0, DefaultSeries(arrayOf<Double?>(3.0, null, Double.NaN, 1.0), "Test").median())
        assertEquals(null, seriesOf("Test", "a", "b").median())
    }

    @Test
    fun distinctValues() {
        assertEquals(3, seriesOf("Test", "a", "b", "a", "c").countUnique())
        assertEquals(2, DefaultSeries(arrayOf<Int?>(1, null, 2, 1, null)).countUnique())
        assertEquals(0, DefaultSeries(arrayOf<Int?>(null)).countUnique())
    }

    @Test
    fun meanAbsoluteDeviation() {
        // The mean is 4: 3 + 2 + 0 + 5
        assertEquals(2.5, DefaultSeries(arrayOf<Int?>(1, 2, null, 4, 9)).meanAbsoluteDeviation())
        assertEquals(null, seriesOf("Test", "a", "b").meanAbsoluteDeviation())
    }

    private fun <K, V> entries(series: Series<K, V>) = series.keys()!!.map { it to series[it] }

    @Test
    fun numbersUnderOtherKeys() {
        val available = booleanArrayOf(true, false, true, true)
        for ((series, values) in listOf(
            DoubleSeries(doubleArrayOf(1.0, 2.0, 3.0, 4.0), available) to listOf(1.0, null, 3.0, 4.0),
            LongSeries(longArrayOf(1, 2, 3, 4), available) to listOf(1L, null, 3L, 4L),
            FloatSeries(floatArrayOf(1f, 2f, 3f, 4f), available) to listOf(1f, null, 3f, 4f),
            IntegerSeries(intArrayOf(1, 2, 3, 4), available) to listOf(1, null, 3, 4),
        )) {
            val keys = arrayOf("a", "b", "c", "d")
            val index = DefaultUniqueIndex(*keys)
            val (byKeys, byIndex, head, tail) = when (series) {
                is DoubleSeries -> listOf(series.reindex(*keys), series.reindex(index), series.head(2), series.tail(2))
                is LongSeries -> listOf(series.reindex(*keys), series.reindex(index), series.head(2), series.tail(2))
                is FloatSeries -> listOf(series.reindex(*keys), series.reindex(index), series.head(2), series.tail(2))
                is IntegerSeries -> listOf(series.reindex(*keys), series.reindex(index), series.head(2), series.tail(2))
                else -> throw IllegalStateException()
            }
            assertEquals(keys.toList().zip(values), entries(byKeys))
            assertEquals(keys.toList().zip(values), entries(byIndex))
            assertEquals(listOf<Pair<Any?, Any?>>(0 to values[0], 1 to null), entries(head))
            assertEquals(listOf<Pair<Any?, Any?>>(2 to values[2], 3 to values[3]), entries(tail))
            assertEquals(series.type, byKeys.type)
            assertEquals(values.filterNotNull().sumOf { (it as Number).toDouble() }, byKeys.sum())
        }
        val series = DoubleSeries(doubleArrayOf(1.0, 2.0))
        assertEquals(listOf(0 to 1.0, 1 to 2.0), entries(series.tail(5)))
        assertFails { series.reindex("a", "b", "c") }
        assertFails { series.reindex("a", "b")["c"] }
    }

    /** The last values, not the first ones under the last keys. */
    @Test
    fun theLastValues() {
        assertEquals(listOf(1 to "b", 2 to "c"), entries(DefaultSeries(arrayOf("a", "b", "c")).tail(2)))
        val series = IndexedSeries("Test", arrayOf(1, 2, 3), arrayOf("a", "b", "c"))
        assertEquals(listOf("b" to 2, "c" to 3), entries(series.tail(2)))
        assertEquals(listOf("a" to 1, "b" to 2), entries(series.head(2)))
    }

    @Test
    fun keysOfTheExtremes() {
        val series = DefaultSeries(arrayOf<Double?>(null, 2.0, Double.NaN, 7.0, -1.0, 7.0, -1.0), "Test")
        assertEquals(4, series.indexMin())
        assertEquals(3, series.indexMax())
        assertEquals(series.min(), series[series.indexMin()!!])
        assertEquals(series.max(), series[series.indexMax()!!])
        val texts = seriesOf("Test", "b", "c", "a")
        assertEquals(2, texts.indexMin())
        assertEquals(1, texts.indexMax())
        val empty = DefaultSeries(arrayOf<Double?>(null, null), "Test")
        assertEquals(null, empty.indexMin())
        assertEquals(null, empty.indexMax())
    }

    @Test
    fun seriesOfString() {
        val s1 = seriesOf("Test", "1.0", "2.0", "3.0", "4.0", "5.0")
        assertEquals(String::class, s1.type)

//        assertEquals(s1, s2)
    }
}