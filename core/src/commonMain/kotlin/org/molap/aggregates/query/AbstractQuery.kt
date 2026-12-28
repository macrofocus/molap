/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.platform.WeakReference
import org.molap.platform.Changes
import org.molap.platform.Kept
import org.molap.platform.copyOnWriteList
import org.molap.platform.tellAll
import org.molap.aggregates.aggregation.Aggregation
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.aggregates.cuboid.DrilledCuboid
import org.molap.dataframe.DataFrame
import kotlin.concurrent.Volatile
import kotlin.reflect.KClass

/**
 * The base of the queries: the operations, each of which gives a query on the result of this one, and the listeners.
 *
 * @author Luc Girardin
 */
abstract class AbstractQuery : Query {
    internal val changes = Changes()

    /** What this query keeps of the data, its groups first of all, made again when it is read after a change. */
    internal open val kept: Kept<*>?
        get() = null

    /** The state of the data that a query of another module, that has no [kept], said it is not dirty in. */
    @Volatile
    private var made: Any? = null

    /** Whether the data, or what the query is made of, changed since its groups were made; set to true when they do. */
    var isDirty: Boolean
        get() = kept?.isOutdated ?: (made !== changes.state)
        set(value) {
            if (value) changes.changed() else made = changes.state
        }
    private val listeners: MutableList<QueryListener>
    override fun drillDown(vararg columns: Any?): Query {
        return CuboidQuery(this, CuboidQuery.DrillDownOperation(*columns), *aggregations)
    }

    override fun drillUp(): Query {
        checkLevel("drill up")
        return CuboidQuery(this, CuboidQuery.DrillUpOperation(), *aggregations)
    }

    override fun slice(value: Any?): Query {
        checkLevel("slice")
        return CuboidQuery(this, CuboidQuery.SliceOperation(value), *aggregations)
    }

    override fun dice(valuesSets: Set<Any?>?): Query {
        checkLevel("dice")
        return CuboidQuery(this, CuboidQuery.DiceOperation(valuesSets), *aggregations)
    }

    override fun pivot(aggregation: Aggregation<Any?>?, columns: Array<Any?>?): Query? {
        checkLevel("pivot")
        return PivotQuery(this, aggregation!!, columns)
    }

    override fun pivot(aggregation: Aggregation<Any?>?): Query {
        checkLevel("pivot")
        return PivotQuery(this, aggregation!!)
    }

    override fun collapse(): Query {
        checkLevel("collapse")
        return CuboidQuery(this, CuboidQuery.CollapseOperation(), *aggregations)
    }

    override fun order(vararg aggregations: Aggregation<Any?>?): Query {
        val a: Array<Aggregation<Any?>> = Array(aggregations.size) { aggregations[it]!! }
        return OrderQuery(this, a)
    }

    override fun on(vararg cuboids: Cuboid): Query {
        return CuboidsQuery(cuboids, *aggregations)
    }

    /** That there is a last level for the [operation] to act on. */
    internal fun checkLevel(operation: String) {
        check(dimensions?.path?.isEmpty() != true) { "The query has no level to $operation" }
    }

    /**
     * The cuboid that has the rows of this query, and no others: that of its groups with, below their levels, those of the
     * columns of the pivots that it is or is made from, [columnLevels] of them, whose dices leave rows out too.
     */
    internal open val detail: Cuboid
        get() = cuboid!!
    internal open val columnLevels: Int
        get() = 0

    /** The class of the values that the groups have at this [level]. */
    internal open fun levelClass(level: Int): KClass<out Any> = cuboid!!.cube!!.dataFrame.getColumnClass(dimensions!!.path[level])

    /**
     * The values of the groups [levels] levels above those of this query, over the rows of its groups: those that its
     * dices leave out do not count. For one state of the query and the data, to be asked for again when they change.
     */
    internal open fun totals(levels: Int): (Group, Aggregation<Any?>) -> Any? = totalsOf(cuboid!!, levels)

    override fun asDataFrame(includeIndex: Boolean): DataFrame<*,*,*> {
        return QueryDataFrame<Any?>(this, includeIndex)
    }

    override fun addQueryListener(listener: QueryListener) {
        listeners.add(listener)
    }

    override fun addWeakQueryListener(listener: QueryListener) {
        val weakListener: WeakQueryListener<*> = WeakQueryListener<Any?>(listener)
        listeners.add(weakListener)
    }

    override fun removeQueryListener(listener: QueryListener) {
        if (listener is WeakQueryListener<*>) {
            val removed = listeners.remove(listener)
//                assert(removed) { listener }
        } else {
            var toRemove: QueryListener? = null
            for (queryListener in listeners) {
                var comparable: QueryListener?
                if (queryListener is WeakQueryListener<*>) {
                    comparable = queryListener.reference
                } else {
                    comparable = queryListener
                }
                if (listener.equals(comparable)) {
                    toRemove = queryListener
                }
            }
            if (toRemove != null) {
                val removed = listeners.remove(toRemove)
//                    assert(removed) { listener }
            }
        }
    }

    override fun removeQueryListeners() {
        listeners.clear()
    }

    /** Tells the listeners that the result may have changed. */
    protected fun notifyQueryChanged() {
        listeners.tellAll { it.queryChanged() }
    }

    private inner class WeakQueryListener<E>(listener: QueryListener) : QueryListener {
        private val l_ref: WeakReference<QueryListener>
        override fun queryChanged() {
            val l: QueryListener? = reference
            if (l != null) {
                l.queryChanged()
            } else {
                removeQueryListener(this)
            }
        }

        val reference: QueryListener?
            get() = l_ref.get()

        override fun toString(): String {
            val l: QueryListener? = reference
            return if (l != null) {
                "Weak[$l]"
            } else {
                super.toString()
            }
        }

        init {
            l_ref = WeakReference<QueryListener>(listener)
        }
    }

    companion object {
        private fun abbreviate(str: String?, maxWidth: Int): String? {
            if (str == null) {
                return null
            }
            return if (str.length <= maxWidth) {
                str
            } else str.substring(0, maxWidth - 3) + "..."
        }
    }

    init {
        listeners = copyOnWriteList<QueryListener>()
    }
}

/**
 * The values of the groups [levels] levels above those of the [cuboid], over the rows that it has of them: those of the
 * cuboid there or, if dices leave some of its rows out, of this one with the levels below collapsed.
 */
internal fun totalsOf(cuboid: Cuboid, levels: Int): (Group, Aggregation<Any?>) -> Any? {
    if (cuboid is DrilledCuboid && cuboid.isDiced(levels)) {
        val totals = cuboid.collapsed(levels)
        return { group, aggregation -> aggregation.compute(totals, group.collapsed(levels)) }
    }
    val above = cuboid.above(levels)
    return { group, aggregation -> aggregation.compute(above, group) }
}

/** The cuboid [levels] levels up. */
internal fun Cuboid.above(levels: Int): Cuboid {
    var above = this
    repeat(levels) { above = above.drillUp()!! }
    return above
}

/** The group [levels] levels up. */
internal fun Group.above(levels: Int): Group {
    var above = this
    repeat(levels) { above = above.drillUp()!! }
    return above
}

/** [AbstractQuery.columnLevels] of any [query]. */
internal fun columnLevelsOf(query: Query): Int = (query as? AbstractQuery)?.columnLevels ?: 0

/** The group of all the rows of this one, [levels] levels below. */
internal fun Group.collapsed(levels: Int): Group {
    var group = this
    repeat(levels) { group = group.drillDown(Cuboid.ALL) }
    return group
}