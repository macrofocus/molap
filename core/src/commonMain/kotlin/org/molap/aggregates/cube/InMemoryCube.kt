/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube

import org.molap.aggregates.aggregation.*
import org.molap.aggregates.cuboid.ApexCuboid
import org.molap.aggregates.cuboid.Cuboid
import org.molap.aggregates.cuboid.DrilledCuboid
import org.molap.aggregates.query.CuboidQuery
import org.molap.aggregates.query.Query
import org.molap.aggregates.query.Structure
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.platform.Monitor
import org.molap.platform.concurrentMap
import org.molap.platform.lock

/**
 * A [Cube] over a data frame held in memory, whose cuboids are computed from its rows.
 *
 * @author Luc Girardin
 */
class InMemoryCube(dataFrame: DataFrame<Any?,Any?,Any?> ) : Cube {
    override val dataFrame: DataFrame<Any?,Any?,Any?>
    private val apex: ApexCuboid
    override val root: Dimensions
    override val dice: Dice
    override val structure: Structure
    /** Read and gone through by any thread, added to by one at a time ([monitor]). */
    private val cuboids: MutableMap<DimensionsDiceStructure, Cuboid> = concurrentMap()
    private val child: MutableMap<Cuboid, Cuboid> = concurrentMap()
    private val monitor = Monitor()
    private val listener: DataFrameListener<Any?,Any?> = object : DataFrameListener<Any?,Any?> {
        override fun dataFrameChanged(event: DataFrameEvent<Any?,Any?>) {
            for (cuboid in cuboids.values) {
                cuboid.isDirty = true
            }
        }
    }

    override val apexCuboid: Cuboid
        get() = apex
    override val rootGroup: Group
        get() = apex.group

    override fun getCuboid(dimensions: Dimensions, dice: Dice, structure: Structure): Cuboid? {
//        assert(dimensions.path.length === dice!!.path.length && dice!!.path.length === structure.getPath().length) { dimensions.toString() + ", " + dice + ", " + structure }
        val key = DimensionsDiceStructure(dimensions, dice, structure)
        cuboids[key]?.let { return it }
        return lock(monitor) {
            cuboids[key]?.let { return it }
//            System.err.println("Creating cuboid for " + dimensions + ", " + dice + ", " + structure);
            val drillUp: Dimensions? = dimensions.drillUp()
            val diceUp: Dice? = dice.drillUp()
            val structureUp: Structure? = structure.drillUp()

            // Recursion
            val parentCuboid: Cuboid? = getCuboid(drillUp!!, diceUp!!, structureUp!!)
            val cuboid = DrilledCuboid(this, parentCuboid!!, dimensions, dice, structure)
            // the parent adds up its statistics from those of its child: not from one whose dice leaves rows out (the
            // dices of the levels above are those of the parent)
            if (dice.last == null) child[parentCuboid] = cuboid
            cuboids[key] = cuboid
            cuboid
        }
    }

    override fun getChildCuboid(cuboid: Cuboid?): Cuboid? {
        // not one whose column the data frame does not have (a wrong name, or taken away): it has no groups to add up
        return child[cuboid ?: return null]?.takeIf { it.dimensions!!.last in dataFrame.columnIndex }
        //
//        for (Dimensions dimensions : cuboids.keySet()) {
//            Dimensions up = dimensions.drillUp();
//            if(up != null && up.equals(cuboid.getDimensions())) {
//                return cuboids.get(dimensions);
//            }
//        }
//        return null;
    }

    /** A query with the [aggregations] of all rows, to drill down from. */
    fun query(vararg aggregations: Aggregation<Any?>): Query {
        return CuboidQuery(apexCuboid, *aggregations)
    }

    /** The sum of the column [name]. */
    fun getSum(name: Any?): SumAggregation {
        return SumAggregation(dataFrame.getColumn(name)!!)
    }

    /** The sum of the column [name] in the rows that the [filter] accepts, all of them if null. */
    fun getSum(name: String?, filter: DistributiveStatistics.RowFilter<Any?>?): SumAggregation {
        return SumAggregation(dataFrame.getColumn(name)!!, filter)
    }

    /** The number of values of the column [name], those missing left out. */
    fun getCount(name: String?): CountAggregation {
        return CountAggregation(dataFrame.getColumn(name)!!)
    }

    /** The least number of the column [name]. */
    fun getMin(name: String?): MinAggregation {
        return MinAggregation(dataFrame.getColumn(name)!!)
    }

    /** The greatest number of the column [name]. */
    fun getMax(name: String?): MaxAggregation {
        return MaxAggregation(dataFrame.getColumn(name)!!)
    }

    /** The mean of the column [name]. */
    fun getMean(name: String?): MeanAggregation {
        return MeanAggregation(dataFrame.getColumn(name)!!)
    }

    /** The variance of the column [name]. */
    fun getVariance(name: String?): VarianceAggregation {
        return VarianceAggregation(dataFrame.getColumn(name)!!)
    }

    /**
     * The variance of the column [name], whose sum of squares is divided by the number of values of the column
     * [population].
     */
    fun getVariance(name: String?, population: String?): VarianceAggregation {
        return VarianceAggregation(dataFrame.getColumn(name)!!, dataFrame.getColumn(population)!!)
    }

    /** The standard deviation of the column [name]. */
    fun getStdDev(name: String?): StdDevAggregation {
        return StdDevAggregation(dataFrame.getColumn(name)!!)
    }

    /** The number of distinct values of the column [name], null not counted. */
    fun getCountDistinct(name: String?): CountDistinctAggregation {
        return CountDistinctAggregation(dataFrame.getColumn(name)!!)
    }

    /** The number of distinct values of the column [name], null counted as one of them. */
    fun getCountDistinctWithNull(name: String?): CountDistinctWithNullAggregation {
        return CountDistinctWithNullAggregation(dataFrame.getColumn(name)!!)
    }

    override fun toString(): String {
        return "InMemoryCube{" +
                "cuboids=" + cuboids.keys +
                '}'
    }

    private class DimensionsDiceStructure(dimensions: Dimensions?, dice: Dice?, structure: Structure?) {
        private val dimensions: Dimensions?
        private val dice: Dice?
        private val structure: Structure?
        override fun equals(o: Any?): Boolean {
            if (this === o) return true
            if (o == null || this::class != o::class) return false
            val that = o as DimensionsDiceStructure
            if (!dice!!.equals(that.dice)) return false
            return if (dimensions != that.dimensions) false else structure == that.structure
        }

        override fun hashCode(): Int {
            var result: Int = dimensions.hashCode()
            result = 31 * result + dice.hashCode()
            result = 31 * result + structure.hashCode()
            return result
        }

        override fun toString(): String {
            return "DimensionsDiceStructure{" +
                    "dimensions=" + dimensions +
                    ", dice=" + dice +
                    ", structure=" + structure +
                    '}'
        }

        init {
            this.dimensions = dimensions
            this.dice = dice
            this.structure = structure
        }
    }

    init {
        this.dataFrame = dataFrame
        root = Dimensions.create()
        dice = Dice.create()
        structure = Structure.create()
        apex = ApexCuboid(this, root)
        cuboids[DimensionsDiceStructure(root, dice, structure)] = apex
        dataFrame.addWeakDataFrameListener(listener)
    }
}