/*
 * Copyright (c) 2021 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggegates.cube

import org.molap.aggregates.cube.UnivariateStatistics
import org.molap.series.Series
import org.molap.series.SeriesFactory
import kotlin.test.Test

class UnivariateStatisticsTest {
    @Test
    fun test() {
        val series: Series<Int, Double?> =
            SeriesFactory.createDouble(doubleArrayOf(0.76, 0.85, 0.85, 0.88, 0.94, 1.07))
        @Suppress("UNCHECKED_CAST")
        val stat = UnivariateStatistics(series as Series<Any, Any>)
        series.print()
        println("25th percentile " + stat.getPercentile(25.0))
        println("Median " + stat.getPercentile(50.0))
        println("75th percentile " + stat.getPercentile(75.0))
        println("25th percentile " + stat.getPercentile(UnivariateStatistics.EstimationType.LEGACY, 25.0))
        println("Median " + stat.getPercentile(UnivariateStatistics.EstimationType.LEGACY, 50.0))
        println("75th percentile " + stat.getPercentile(UnivariateStatistics.EstimationType.LEGACY, 75.0))
    }

//    @Test
//    fun test2() {
//        val series: MutableSeries<Int, Double> =
//            SeriesFactory.createDouble(doubleArrayOf(15.0, 20.0, 35.0, 40.0, 50.0), booleanArrayOf(true, true, true, true, true))
//        val stat = UnivariateStatistics(series)
//        series.print()
//        println("0th percentile " + stat.getPercentile(0.0))
//        println("25th percentile " + stat.getPercentile(25.0))
//        println("Median " + stat.getPercentile(50.0))
//        println("75th percentile " + stat.getPercentile(75.0))
//        println("100th percentile " + stat.getPercentile(100.0))
//    }

//    @Test
//    fun testBR() {
//        val series: Series<Int, Double> = SeriesFactory.createDouble(
//            doubleArrayOf(
//                1.00,
//                1.00,
//                1.00,
//                1.25,
//                1.25,
//                1.25,
//                1.25,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.57,
//                2.00
//            )
//        )
//        val stat = UnivariateStatistics(series)
//        series.print()
//        var previousValue: Double? = null
//        for (key in series.keys()) {
//            val value: Double = series.get(key)
//            if (value != previousValue) {
//                val wikipedia: Double = stat.getPercentileRankWikipedia(value)
//                val p2: Double = stat.getPercentileRankWikipediaNmin1(value)
//                val p: Double = stat.toPercentile(value)
//                val inc: Double = stat.getPercentileRankInc(value)
//                println("$value -> $p2, $p, $wikipedia, $inc")
//                previousValue = value
//            }
//        }
////        System.out.println("0th percentile " + stat.getPercentile(0));
////        System.out.println("25th percentile " + stat.getPercentile(25));
////        System.out.println("Median " + stat.getPercentile(50));
////        System.out.println("75th percentile " + stat.getPercentile(75));
////        System.out.println("100th percentile " + stat.getPercentile(100));
//    }

//    @Test
//    fun testExtreme() {
//        val series: MutableSeries<Int, Double> = SeriesFactory.createDouble(
//            doubleArrayOf(
//                0.5,
//                1.00,
//                1.00,
//                1.00,
//                1.25,
//                1.25,
//                1.25,
//                1.25,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.50,
//                1.57,
//                2.00
//            ), booleanArrayOf(
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true
//            )
//        )
//        val stat = UnivariateStatistics(series)
//        series.print()
//        var previousValue: Double? = null
//        for (key in series.keys()) {
//            val value: Double = series.get(key)
//            if (value != previousValue) {
//                val p2: Double = stat.getPercentileRankWikipediaNmin1(value)
//                val p: Double = stat.toPercentile(value)
//                println("$value -> $p2, $p")
//                previousValue = value
//            }
//        }
////        System.out.println("0th percentile " + stat.getPercentile(0));
////        System.out.println("25th percentile " + stat.getPercentile(25));
////        System.out.println("Median " + stat.getPercentile(50));
////        System.out.println("75th percentile " + stat.getPercentile(75));
////        System.out.println("100th percentile " + stat.getPercentile(100));
//    }

//    @Test
//    fun testTen() {
//        val series: MutableSeries<Int, Double> = SeriesFactory.createDouble(
//            doubleArrayOf(
//                1.00,
//                2.00,
//                3.00,
//                4.00,
//                5.00,
//                6.00,
//                7.00,
//                8.00,
//                9.00,
//                10.00
//            ), booleanArrayOf(
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true,
//                true
//            )
//        )
//        val stat = UnivariateStatistics(series)
//        series.print()
//        var previousValue: Double? = null
//        for (key in series.keys()) {
//            val value: Double = series.get(key)
//            if (value != previousValue) {
//                val p2: Double = stat.getPercentileRankWikipediaNmin1(value)
//                val p: Double = stat.toPercentile(value)
//                println("$value -> $p2, $p")
//                previousValue = value
//            }
//        }
//        println("0th percentile " + stat.getPercentile(0.0))
//        println("25th percentile " + stat.getPercentile(25.0))
//        println("Median " + stat.getPercentile(50.0))
//        println("75th percentile " + stat.getPercentile(75.0))
//        println("100th percentile " + stat.getPercentile(100.0))
//    }
}