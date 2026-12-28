/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.dataframe.CorrelationMethod
import org.molap.dataframe.Interpolation
import org.molap.dataframe.RankMethod
import org.molap.dataframe.clip
import org.molap.dataframe.corr
import org.molap.dataframe.cov
import org.molap.dataframe.cumCount
import org.molap.dataframe.cumMax
import org.molap.dataframe.cumSum
import org.molap.dataframe.cut
import org.molap.dataframe.entropy
import org.molap.dataframe.kurtosis
import org.molap.dataframe.mode
import org.molap.dataframe.pctChange
import org.molap.dataframe.qcut
import org.molap.dataframe.quantile
import org.molap.dataframe.skew
import org.molap.dataframe.describe
import org.molap.dataframe.max
import org.molap.dataframe.mean
import org.molap.dataframe.median
import org.molap.dataframe.min
import org.molap.dataframe.percentile
import org.molap.dataframe.rank
import org.molap.dataframe.std
import org.molap.dataframe.sum
import org.molap.dataframe.valueCounts
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class Statistics {
    private val sales = Data.sales()

    @Test
    fun columns() {
        // tag::column-statistics[]
        println(sales.sum("units"))               // 55.0
        println(sales.mean("units"))              // 4.583…
        println(sales.median("units"))            // 4.0
        println(sales.min("price"))               // 480.0
        println(sales.max("price"))               // 1200.0
        println(sales.std("units"))               // the sample standard deviation
        println(sales.percentile("units", 90.0))  // 7.9
        // end::column-statistics[]
        assertEquals(55.0, sales.sum("units"))
        assertEquals(4.0, sales.median("units"))
        assertEquals(480.0, sales.min("price"))
    }

    @Test
    fun describeAll() {
        // tag::describe[]
        val summary = sales.describe()
        // a row per column: name, type, count, unique, nulls, top, freq, mean, std, min, p25, median, p75, max
        // end::describe[]
        assertEquals(listOf("name", "type", "count", "unique", "nulls", "top", "freq", "mean", "std", "min", "p25", "median", "p75", "max"), summary.columns().toList())
        assertEquals(6, summary.rowCount)
    }

    @Test
    fun counts() {
        // tag::value-counts[]
        val products = sales.valueCounts("product")
        // product | count
        // Phone  | 5
        // Laptop | 4
        // Tablet | 3
        // end::value-counts[]
        assertEquals(listOf("product", "count"), products.columns().toList())
        assertEquals(listOf(5, 4, 3), products.valuesOf(products.columns().last()))
    }

    @Test
    fun correlation() {
        // tag::corr[]
        val matrix = sales.corr("units", "price")
        // column | units | price
        // units  | 1.0   | -0.39…
        // price  | -0.39…| 1.0
        // end::corr[]
        assertEquals(listOf("column", "units", "price"), matrix.columns().toList())
        println(matrix.valuesOf("price"))
        assertEquals(2, matrix.rowCount)
    }

    @Test
    fun ranks() {
        // tag::rank[]
        val ranked = sales.rank("units", into = "rank", descending = true)
        // end::rank[]
        assertEquals(1.0, (ranked.getValueAt(1, "rank") as Number).toDouble())
    }

    @Test
    fun moreStatistics() {
        // tag::more-statistics[]
        println(sales.skew("units"))                                  // 0.60…: a longer tail of large orders
        println(sales.kurtosis("units"))                              // -0.61… (excess kurtosis, as Fisher)
        println(sales.cov("units", "price"))                          // the sample covariance
        println(sales.mode("price"))                                  // [650.0]: every most frequent value
        println(sales.entropy("units"))                               // the units as weights, in nats
        println(sales.quantile("units", 0.9))                         // 7.9, interpolated linearly
        println(sales.quantile("units", 0.9, Interpolation.NEAREST))  // 8.0
        val spearman = sales.corr("units", "price", method = CorrelationMethod.SPEARMAN)
        // end::more-statistics[]
        assertEquals(0.6045, sales.skew("units")!!, 1e-3)
        assertEquals(-0.6135, sales.kurtosis("units")!!, 1e-3)
        assertEquals(listOf<Any?>(650.0), sales.mode("price"))
        assertEquals(7.9, sales.quantile("units", 0.9)!!, 1e-9)
        assertEquals(8.0, sales.quantile("units", 0.9, Interpolation.NEAREST))
        assertEquals(listOf("column", "units", "price"), spearman.columns().toList())
        assertEquals(1.0, (spearman.getValueAt(0, "units") as Number).toDouble(), 1e-12)
    }

    @Test
    fun rankMethods() {
        // tag::rank-methods[]
        val ranked = sales
            .rank("units", into = "average", method = RankMethod.AVERAGE)  // ties share the mean of their ranks
            .rank("units", into = "min", method = RankMethod.MIN)          // the lowest of them, as in sports
            .rank("units", into = "dense", method = RankMethod.DENSE)      // no gap after ties
            .rank("units", into = "ordinal", method = RankMethod.ORDINAL)  // one each, in the order of the rows
        // units | average | min | dense | ordinal
        // 3     | 4.5     | 4   | 3     | 4
        // 10    | 12.0    | 12  | 9     | 12
        // end::rank-methods[]
        assertEquals(listOf<Any?>(4.5, 4, 3, 4), listOf("average", "min", "dense", "ordinal").map { ranked.getValueAt(0, it) })
        assertEquals(listOf<Any?>(4.5, 4, 3, 5), listOf("average", "min", "dense", "ordinal").map { ranked.getValueAt(9, it) })
    }

    @Test
    fun cumulative() {
        // tag::cumulative[]
        val running = sales
            .cumSum("units", into = "units so far")
            .cumMax("units", into = "largest so far")
            .cumCount("units", into = "orders so far")
            .pctChange("price", into = "price change")     // (price - previous) / previous
        // units | units so far | largest so far | orders so far | price change
        // 3     | 3            | 3              | 1             | null
        // 10    | 13           | 10             | 2             | -0.458…
        // 7     | 20           | 10             | 3             | 0.0
        // end::cumulative[]
        assertEquals(listOf(3, 13, 20), running.valuesOf("units so far").take(3).map { (it as Number).toInt() })
        assertEquals(listOf<Any?>(3, 10, 10), running.valuesOf("largest so far").take(3))
        assertEquals(listOf(1, 2, 3), running.valuesOf("orders so far").take(3).map { (it as Number).toInt() })
        assertNull(running.getValueAt(0, "price change"))
        assertEquals(-550.0 / 1200.0, (running.getValueAt(1, "price change") as Number).toDouble(), 1e-12)
    }

    @Test
    fun binning() {
        // tag::cut-clip[]
        val binned = sales
            .cut("units", doubleArrayOf(2.0, 5.0), labels = listOf("small", "medium", "large"), into = "size")
            .qcut("price", bins = 2, labels = listOf("cheaper half", "dearer half"), into = "price band")
            .clip("units", upper = 6.0, into = "units capped")
        // units | size   | price  | price band   | units capped
        // 3     | medium | 1200.0 | dearer half  | 3
        // 10    | large  | 650.0  | cheaper half | 6
        // 2     | small  | 1200.0 | dearer half  | 2   (row 4)
        // end::cut-clip[]
        assertEquals(listOf<Any?>("medium", "large", "large", "medium", "small"), binned.valuesOf("size").take(5))
        assertEquals(listOf<Any?>("dearer half", "cheaper half", "cheaper half", "cheaper half"), binned.valuesOf("price band").take(4))
        assertEquals(listOf<Any?>(3, 6, 6, 4), binned.valuesOf("units capped").take(4))
    }
}
