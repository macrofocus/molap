/*
 * Copyright (c) 2021 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.series.doubleSeriesOf
import org.molap.series.seriesOf

/**
 * Measures the series of doubles and of objects, by computing their mean.
 *
 * @author Luc Girardin
 */
class Benchmark {
    /** The number of values of the series measured. */
    val size = 10000

    /** Computes the mean of a series of doubles in a primitive array. */
    fun doubleSeriesOf() {
//        val s1 = seriesOf("s1", 1.0, 2.0, 3.0, 4.0)
//        val s1 = randomDoubleSeriesOf("s1", 1000)
        val s1 = doubleSeriesOf("s1", size - 1, {
            (it + 1).toDouble()
        })
        val mean = s1.mean()
        if(mean != size / 2.0) {
            println("Error: " + s1.mean())
        }
    }

    /** Computes the mean of a series of doubles held as objects. */
    fun seriesOf() {
//        val s1 = seriesOf("s1", 1.0, 2.0, 3.0, null)
//        val s1 = randomSeriesOf("s1", 1000)
        val s1 = seriesOf("s1", size - 1, {
            (it + 1).toDouble()
        })
        val mean = s1.mean()
        if(mean != size / 2.0) {
            println("Error: " + s1.mean())
        }
    }
}

/** Runs both, and prints the time that each takes. */
fun main() {
    val benchmark = Benchmark()

    val benchmarks = arrayOf(benchmark::doubleSeriesOf, benchmark::seriesOf)

    benchmarks.forEach { b ->
        val start = System.currentTimeMillis()

        repeat(100000) {
            b.invoke()
        }

        val end = System.currentTimeMillis()
        println("" + b + ": "+ (end - start) + "ms")
    }

}

