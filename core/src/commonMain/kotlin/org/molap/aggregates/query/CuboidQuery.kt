/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.platform.Kept
import org.molap.aggregates.aggregation.Aggregation
import org.molap.aggregates.cube.Dimensions
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener

/**
 * A query on a [Cuboid], or on that of another query after an [Operation]; its groups are computed again when the data
 * changes.
 *
 * @author Luc Girardin
 */
class CuboidQuery : AbstractQuery {
    /** Looked for again after a change, which may be of another thread. */
    private val found = Kept(changes) {
        val query = query
        val cuboid: Cuboid = (if (query == null) source else operation!![query.cuboid])!!
        val dice = dice
        if (dice == null) cuboid else cuboid.dice(dice)!!
    }
    override val cuboid: Cuboid
        get() = found.value

    /** The cuboid of a query that is not made from another one. */
    private var source: Cuboid? = null
    private var query: Query? = null
    private var operation: Operation? = null

    /** The dice on top of the cuboid that the operation gives, if set ([setDice]). */
    private var dice: Set<Any?>? = null
    override val aggregations: Array<Aggregation<Any?>>
    override val kept = Kept(changes) { cuboid.groups!!.toList() }
    override val groups: List<Group>
        get() = kept.value
    /** Follows the query that this one is made from. */
    val queryListener: QueryListener = object : QueryListener {
        override fun queryChanged() {
            isDirty = true
            notifyQueryChanged()
        }
    }
    /** Follows the data frame of the cube. */
    val dataFrameListener: DataFrameListener<Any?,Any?> = object : DataFrameListener<Any?,Any?> {
        override fun dataFrameChanged(event: DataFrameEvent<Any?,Any?>) {
            isDirty = true
            notifyQueryChanged()
        }
    }

    constructor(cuboid: Cuboid?, vararg aggregations: Aggregation<Any?>) {
//        assert(cuboid != null)
        source = cuboid
        this.aggregations = arrayOf(*aggregations)
        cuboid!!.cube!!.dataFrame.addWeakDataFrameListener(dataFrameListener)
    }

    constructor(query: Query?, operation: Operation?, vararg aggregations: Aggregation<Any?>) {
//        assert(query != null)
        this.query = query
        this.operation = operation
        this.aggregations = arrayOf(*aggregations)
        this.query!!.addWeakQueryListener(queryListener)
    }

    override fun getValue(path: Group?, aggregation: Aggregation<Any?>): Any? {
        return aggregation.compute(cuboid, path)
    }

    override val dimensions: Dimensions
        get() { return cuboid.dimensions!! }

    override fun drillDown(vararg columns: Any?): CuboidQuery {
        return CuboidQuery(this, DrillDownOperation(*columns), *aggregations)
    }

    /**
     * Keeps the groups of the [valuesSets] only. The dice of a query made by [dice] is replaced; on any other query it is a
     * [dice] of what the query is, which replaces that of a former call. The queries made from this one are then as
     * if made from a query diced so: [drillUp] takes the dice off with its level, [dice] and [slice] replace it.
     */
    override fun setDice(valuesSets: Set<Any?>) {
        if (operation is DiceOperation) {
            operation = DiceOperation(valuesSets)
        } else {
            checkLevel("dice")
            dice = valuesSets
        }
        isDirty = true
        notifyQueryChanged()
    }

    /** What a query does to the cuboid of the query it was made from. */
    interface Operation {
        /** The cuboid that the operation gives of the [cuboid]. */
        operator fun get(cuboid: Cuboid?): Cuboid?
    }

    /** Adds the columns as levels below the present ones ([Cuboid.drillDown]). */
    class DrillDownOperation(vararg columns: Any?) : Operation {
        private val columns: Array<out Any?>
        override fun get(cuboid: Cuboid?): Cuboid? {
            for (column in columns) {
            }
//            assert(cuboid != null && columns != null) { cuboid.toString() + ", " + columns }
            return cuboid!!.drillDown(*columns)
        }

        init {
            this.columns = columns
        }
    }

    /** Removes the innermost level ([Cuboid.drillUp]). */
    class DrillUpOperation : Operation {
        override fun get(cuboid: Cuboid?): Cuboid? {
            return cuboid!!.drillUp()
        }
    }

    /** Keeps a single value of the innermost level ([Cuboid.slice]). */
    class SliceOperation(private val slice: Any?) : Operation {
        override fun get(cuboid: Cuboid?): Cuboid? {
            return cuboid!!.slice(slice)
        }
    }

    /** Keeps some of the values of the innermost level ([Cuboid.dice]). */
    class DiceOperation(private val dice: Set<Any?>?) : Operation {
        override fun get(cuboid: Cuboid?): Cuboid? {
            return cuboid!!.dice(dice)
        }
    }

    /** Gathers the values of the innermost level into a single one, [Cuboid.ALL] ([Cuboid.collapse]). */
    class CollapseOperation : Operation {
        override fun get(cuboid: Cuboid?): Cuboid? {
            return cuboid!!.collapse()
        }
    }
}