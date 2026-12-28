/*
 * Copyright (c) 2021 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.series

import kotlin.reflect.KClass

/**
 * Creates the series that hold the values given, of the class that suits them.
 *
 * @author Luc Girardin
 */
class SeriesFactory private constructor() {
//    private fun <V> build(vararg values: V?): MutableSeries<Int?, V> {
//        return if (values::class == Int::class) {
//            IntegerSeries(values as Array<Int?>) as MutableSeries<Int?, V>
//        } else {
//            DefaultSeries<V?>(values)
//        }
//    }

    private fun <V> build(name: Any, values: Array<V>): MutableSeries<Int, V> {
        return DefaultSeries(values, name)
    }

    private fun <V> buildInteger(values: IntArray, available: BooleanArray): Series<Int, Int?> {
        return IntegerSeries(values, available)
    }

    private fun <V> buildLong(values: LongArray, available: BooleanArray): Series<Int, Long?> {
        return LongSeries(values, available)
    }

    private fun <V> buildFloat(values: FloatArray, available: BooleanArray): Series<Int, Float?> {
        return FloatSeries(values, available)
    }
//
//    private fun <V> buildDouble(vararg values: Double): Series<Int, Double?> {
//        return DoubleSeries(values)
//    }

    private fun <V> buildDouble(values: DoubleArray): Series<Int, Double?> {
        return DoubleSeries(values)
    }

    private fun <V> buildDouble(values: DoubleArray, available: BooleanArray): MutableSeries<Int, Double?> {
        return DoubleSeries(values, available)
    }

    private fun <V> build(values: Array<V>, type: KClass<out Any> = Any::class): MutableSeries<Int, V> {
        return DefaultSeries(values, type = type)
    }

    private fun <V> build(name: Any, values: Array<V>, type: KClass<out Any> = Any::class): MutableSeries<Int, V> {
        return DefaultSeries(values, name, type)
    }

    private fun <K, V> build(name: Any, values: Array<V>, keys: Array<K>): Series<K, V> {
        return IndexedSeries(name, values, keys)
    }

//    private fun <V> build(name: Any, dictionary: Array<V>, pointers: ByteArray): Series<Int, V> {
//        return ByteDictionarySeries<V>(name, dictionary, pointers)
//    }
//
//    private fun <V> build(name: Any, dictionary: Array<V>, pointers: ShortArray): Series<Int, V> {
//        return ShortDictionarySeries<V>(name, dictionary, pointers)
//    }

    companion object {
        /** The factory that the functions of this companion use. */
        val instance = SeriesFactory()

//        fun <V> create(vararg values: V): MutableSeries<Int?, V> {
//            return instance.build(*values)
//        }

        /** A series of integers, those that are not [available] missing. */
        fun createInteger(values: IntArray, available: BooleanArray): Series<Int, Int?> {
            return instance.buildInteger<Any>(values, available)
        }

        /** A series of longs, those that are not [available] missing. */
        fun createLong(values: LongArray, available: BooleanArray): Series<Int, Long?> {
            return instance.buildLong<Any>(values, available)
        }

        /** A series of floats, those that are not [available] missing. */
        fun createFloat(values: FloatArray, available: BooleanArray): Series<Int, Float?> {
            return instance.buildFloat<Any>(values, available)
        }

        /** A series of doubles, none of them missing. */
        fun createDouble(values: DoubleArray): Series<Int, Double?> {
            return instance.buildDouble<Any>(values)
        }

        /** A series of doubles, those that are not [available] missing. */
        fun createDouble(values: DoubleArray, available: BooleanArray): Series<Int, Double?> {
            return instance.buildDouble<Any>(values, available)
        }

        /** A series of the [values], of the class [type]. */
        fun <V> create(values: Array<V>, type: KClass<out Any> = Any::class): Series<Int, out V> {
            return instance.build(values, type)
        }

        /** A series of the [values] under a [name]. */
        fun <V> create(name: Any, values: Array<V>): Series<Int, V> {
            return instance.build(name, values)
        }

        /** A series of the [values], of the class [type], under a [name]. */
        fun <V> create(name: Any, values: Array<V>, type: KClass<out Any> = Any::class): Series<Int, V> {
            return instance.build(name, values, type)
        }

        /** A series of the [values] under a [name], each with its key among the [keys]. */
        fun <K, V> create(name: Any, values: Array<V>, keys: Array<K>): Series<K, V> {
            return instance.build(name, values, keys)
        }

    //        fun <V> create(name: Any, dictionary: Array<V>, pointers: ByteArray): Series<Int, V> {
//            return instance.build(name, dictionary, pointers)
//        }

//        fun <V> create(name: Any, dictionary: Array<V>, pointers: ShortArray): Series<Int, V> {
//            return instance.build(name, dictionary, pointers)
//        }
    }
}
