/*
 * Copyright (c) 2021 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.series

import kotlin.random.Random

//fun <V> seriesOf(name: Any, sequence: Sequence<V>) : Series<Int,V> {
//    return DefaultSeries<V>(name, sequence.toList().toTypedArray())
//}
//
//fun <V> seriesOf(name: Any, sequence: List<V>) : Series<Int,V> {
//    val array: Array<V> = sequence.toTypedArray()
//    return DefaultSeries<V>(name, sequence.toTypedArray())
//}

/** A series of these [values] under a [name]. */
fun <V> seriesOf(name: Any, vararg values : V) : ImmutableSeries<V> {
    return ImmutableSeries(name, values)
}

/** A series of these doubles, some of which may be null, under a [name]. */
fun seriesOf(name: Any, vararg values : Double?) : ImmutableSeries<Double?> {
    return ImmutableSeries(name, values)
}

/** A series of these doubles under a [name], held in a primitive array. */
fun seriesOf(name: Any, vararg values : Double) : DoubleSeries {
    return DoubleSeries(name, values)
}

/** A series of [size] random numbers from 0 to 1 under a [name]. */
fun seriesOf(name: Any, size : Int) : ImmutableSeries<Double> {
    return seriesOf(name, size, {
        Random.nextDouble()
    })
}


/** A series of [size] random numbers from 0 to 1 under a [name], held in a primitive array. */
fun randomDoubleSeriesOf(name: Any, size : Int) : DoubleSeries {
    return doubleSeriesOf(name, size, {
        Random.nextDouble()
    })
}

/**
 * A series of the [size] doubles that [init] gives for the positions from 0, under a [name], held in a primitive array.
 */
fun doubleSeriesOf(name: Any, size: Int, init: (Int) -> Double) : DoubleSeries {
    val array = DoubleArray(size, {
        init.invoke(it)
    })
    return DoubleSeries(name, array)
}

/** A series of the [size] values that [init] gives for the positions from 0, under a [name]. */
inline fun <reified V> seriesOf(name: Any, size: Int, init: (Int) -> V) : ImmutableSeries<V> {
    val array = Array(size, {
        init.invoke(it)
    })
    return ImmutableSeries(name, array)
}