/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.aggregates.aggregation.*
import org.molap.series.Series

/** The column that an aggregation reads, through the rows of its data frame, whatever their types. */
@Suppress("UNCHECKED_CAST")
private fun <Column> DataFrame<*, Column, *>.aggregated(column: Column): Series<Any?, Any?> =
    getColumn(column) as Series<Any?, Any?>

/** The rows of the group, as a data frame. */
fun DataFrame<*,*,*>.getDataFrameAggregation(): DataFrameAggregation {
    return DataFrameAggregation()
}

/** The first of the distinct values of the [column] in the group. */
fun <Column> DataFrame<*,Column,*>.getFirst(column: Column): FirstAggregation {
    return FirstAggregation(aggregated(column))
}

/** The same [value] for every group. */
fun DataFrame<*,*,*>.getConstant(value: Any?): ConstantAggregation {
    return ConstantAggregation(value)
}

//    fun getRandom(min: Double, max: Double): RandomAggregation? {
//        return RandomAggregation(min, max)
//    }

/** The sum of the [column] in the group. */
fun <Column> DataFrame<*,Column,*>.getSum(column: Column): SumAggregation {
    return SumAggregation(aggregated(column))
}

/** The number of values of the [column] in the group, those missing left out. */
fun <Column> DataFrame<*,Column,*>.getCount(column: Column): CountAggregation {
    return CountAggregation(aggregated(column))
}

/** The count, sum, minimum, maximum and what follows from them of the [column] in the group. */
fun <Column> DataFrame<*,Column,*>.getDistributiveStatistics(column: Column): DistributiveStatisticsAggregation {
    return DistributiveStatisticsAggregation(aggregated(column))
}

/** The least number of the [column] in the group. */
fun <Column> DataFrame<*,Column,*>.getMin(column: Column): MinAggregation {
    return MinAggregation(aggregated(column))
}

/** The greatest number of the [column] in the group. */
fun <Column> DataFrame<*,Column,*>.getMax(column: Column): MaxAggregation {
    return MaxAggregation(aggregated(column))
}

/** The mean of the [column] in the group. */
fun <Column> DataFrame<*,Column,*>.getMean(column: Column): MeanAggregation {
    return MeanAggregation(aggregated(column))
}

/** The variance of the [column] in the group. */
fun <Column> DataFrame<*,Column,*>.getVariance(column: Column): VarianceAggregation {
    return VarianceAggregation(aggregated(column))
}

/**
 * The variance of the [column] in the group, whose sum of squares is divided by the number of values of the column
 * [population].
 */
fun <Column> DataFrame<*,Column,*>.getVarianceByPopulation(column: Column, population: Column): VarianceAggregation {
    return VarianceAggregation(aggregated(column), aggregated(population))
}

/** The standard deviation of the [column] in the group. */
fun <Column> DataFrame<*,Column,*>.getStdDev(column: Column): StdDevAggregation {
    return StdDevAggregation(aggregated(column))
}

/** The median, percentiles and other statistics of the [column] in the group. */
fun <Column> DataFrame<*,Column,*>.getUnivariateStatistics(column: Column): UnivariateStatisticsAggregation? {
    return UnivariateStatisticsAggregation(aggregated(column))
}

/** The median of the [column] in the group. */
fun <Column> DataFrame<*,Column,*>.getMedian(column: Column): MedianAggregation? {
    return MedianAggregation(aggregated(column))
}

/** The first quartile (25th percentile) of the [column] in the group. */
fun <Column> DataFrame<*,Column,*>.getFirstQuartile(column: Column): FirstQuartileAggregation? {
    return FirstQuartileAggregation(aggregated(column))
}

/** The third quartile (75th percentile) of the [column] in the group. */
fun <Column> DataFrame<*,Column,*>.getThirdQuartile(column: Column): ThirdQuartileAggregation {
    return ThirdQuartileAggregation(aggregated(column))
}

//fun <Column> DataFrame<*,Column,*>.getWeightedSum(weight: Column, column: Column): Aggregation<*> {
//    return SumAggregation(getColumn(column)!!.multiply(getColumn(weight)))
//}

//fun <Column> DataFrame<*,Column,*>.getWeightedMean(weight: Column, column: Column): Aggregation<*> {
//    return getWeightedSum(weight, column).divide(getSum(weight))
//}

/** The number of distinct values of the [column] in the group, null not counted. */
fun <Column> DataFrame<*,Column,*>.getCountDistinct(column: Column): CountDistinctAggregation {
    return CountDistinctAggregation(aggregated(column))
}

/** The number of distinct values of the [column] in the group, null counted as one of them. */
fun <Column> DataFrame<*,Column,*>.getCountDistinctWithNull(column: Column): CountDistinctWithNullAggregation {
    return CountDistinctWithNullAggregation(aggregated(column))
}

//fun <Column> DataFrame<*,Column,*>.getCentroid(column: Column?): CentroidAggregation? {
//    return CentroidAggregation(getColumn(column))
//}
