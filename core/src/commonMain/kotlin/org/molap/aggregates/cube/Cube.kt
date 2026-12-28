/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube

import org.molap.aggregates.cuboid.Cuboid
import org.molap.aggregates.query.Structure
import org.molap.dataframe.DataFrame

/**
 * Models a multidimensional dataset, where that data are aggregated across an arbitrary number of dimensions.
 * It can also be seen as a lattice of cuboids.
 *
 * @author Luc Girardin
 */
interface Cube  {
    /** The data that the cube is made of. */
    val dataFrame: DataFrame<Any?,Any?,Any?>
    /** The cuboid without any level, whose only group has all rows. */
    val apexCuboid: Cuboid?
    /** The group of all rows. */
    val rootGroup: Group?
    /** The dimensions of the [apexCuboid]: none. */
    val root: Dimensions?
    /** The dice of the [apexCuboid], which has no level. */
    val dice: Dice?
    /** The structure of the [apexCuboid], which has no level. */
    val structure: Structure?
    /**
     * The cuboid of the rows grouped by the [dimensions], with the values that the [dice] keeps at each level and the
     * levels that the [structure] says are collapsed.
     */
    fun getCuboid(dimensions: Dimensions, dice: Dice, structure: Structure): Cuboid?
    /**
     * A cuboid with one more level than this one, that holds all of its rows, if one was made: its statistics can be
     * added up. Null if there is none.
     */
    fun getChildCuboid(cuboid: Cuboid?): Cuboid?
//    fun query(vararg aggregations: Aggregation?): Query?
//    fun getSum(name: String?): SumAggregation?
//    fun getSum(name: String?, filter: DistributiveStatistics.RowFilter?): SumAggregation?
//    fun getCount(name: String?): CountAggregation?
//    fun getMin(name: String?): MinAggregation?
//    fun getMax(name: String?): MaxAggregation?
//    fun getMean(name: String?): MeanAggregation?
//    fun getVariance(name: String?): VarianceAggregation?
//    fun getVariance(name: String?, population: String?): VarianceAggregation?
//    fun getStdDev(name: String?): StdDevAggregation?
//    fun getCountDistinct(name: String?): CountDistinctAggregation?
//    fun getCountDistinctWithNull(name: String?): CountDistinctWithNullAggregation?
}