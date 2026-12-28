/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.aggregates.AggregateDataFrame
import org.molap.aggregates.aggregation.Aggregation
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.dataframe.*
import org.molap.index.DefaultUniqueIndex
import org.molap.index.MultiKey
import org.molap.index.UniqueIndex
import org.molap.series.AbstractSeries
import org.molap.series.Series
import kotlin.concurrent.Volatile
import kotlin.reflect.KClass

/**
 * The result of a [Query] as a data frame: a row per group and a column per aggregation, after the columns of the
 * levels if they are included.
 *
 * @author Luc Girardin
 */
class QueryDataFrame<C>(query: Query, includeIndex: Boolean) : AbstractDataFrame<Group?, String?, Any?>(), AggregateDataFrame<C> {
    private val query: Query
    private val includeIndex: Boolean
    override val rowIndex: UniqueIndex<Group?>
        get() {
            val indexes = indexes
            return indexes.rows ?: DefaultUniqueIndex<Group?>(*query.groups!!.let { groups -> Array<Group?>(groups.size) { groups[it] as Group } }).also { indexes.rows = it }
        }
    override val columnIndex: UniqueIndex<String?>
        get() {
            val indexes = indexes
            return indexes.columns ?: DefaultUniqueIndex<String?>(*columnNames()).also { indexes.columns = it }
        }
    /** The indexes made since the last change, which has others: one made of the data before it, by another thread, is not kept. */
    private class Indexes {
        @Volatile
        var rows: UniqueIndex<Group?>? = null

        @Volatile
        var columns: UniqueIndex<String?>? = null
    }

    @Volatile
    private var indexes = Indexes()

    /** The names, and the aggregations that they are of: a pivot has others after a change. */
    @Volatile
    private var named: Pair<Array<Aggregation<Any?>>, Array<String>>? = null

    /**
     * The names of the levels, then those of the aggregations, numbered ("shop (2)") if a column before has the same: an
     * item of a pivot may have the name of a level, which would hide it.
     */
    private fun columnNames(): Array<String> {
        val aggregations: Array<Aggregation<Any?>> = query.aggregations
        var names: Array<String>? = named?.takeIf { it.first === aggregations }?.second
        if (names == null) {
            val levels: List<String> = if (includeIndex) query.dimensions!!.path.map { it.toString() } else emptyList()
            val own: List<String> = aggregations.map { it.name!! }
            val all: MutableSet<String> = (levels + own).toHashSet()
            val before: MutableSet<String> = levels.toHashSet()
            names = (levels + own.map { name ->
                if (before.add(name)) {
                    name
                } else {
                    var i = 2
                    while (!all.add("$name ($i)")) i++
                    "$name ($i)"
                }
            }).toTypedArray()
            named = aggregations to names
        }
        return names
    }
    private val queryListener: QueryListener = object : QueryListener {
        override fun queryChanged() {
            indexes = Indexes()
            notifyDataFrameChanged(DataFrameEvent<Group?, String?>(emptyList(), null, true))
        }
    }
    override val cuboid: Cuboid?
        get() = query.cuboid

    override fun drillDown(vararg columns: C): AggregateDataFrame<C> {
        return QueryDataFrame<C>(query.drillDown(*columns), includeIndex)
    }

    override fun drillUp(): AggregateDataFrame<C> {
        return QueryDataFrame<C>(query.drillUp(), includeIndex)
    }

    override fun slice(value: Any?): AggregateDataFrame<C> {
        return QueryDataFrame<C>(query.slice(value), includeIndex)
    }

    override fun dice(valuesSets: Set<Any?>?): AggregateDataFrame<C> {
        return QueryDataFrame<C>(query.dice(valuesSets), includeIndex)
    }

    override fun collapse(): AggregateDataFrame<C> {
        return QueryDataFrame<C>(query.collapse(), includeIndex)
    }

    override fun order(vararg aggregations: Aggregation<Any?>?): AggregateDataFrame<C> {
        return QueryDataFrame<C>(query.order(*aggregations), includeIndex)
    }

    override fun pivot(aggregation: Aggregation<Any?>?): AggregateDataFrame<C> {
        return QueryDataFrame<C>(query.pivot(aggregation), includeIndex)
    }

    override fun on(vararg cuboids: Cuboid): AggregateDataFrame<C> {
        return QueryDataFrame<C>(query.on(*cuboids), includeIndex)
    }

    override fun getRowClass(row: Group?): KClass<*>? {
        return Any::class
    }

    override fun getColumnClass(column: String?): KClass<out Any> {
        var columnIndex: Int = columnIndex.getAddress(column!!)
        return if (columnIndex >= 0) {
            if (includeIndex) {
                if (columnIndex < query.dimensions!!.path.size) {
                    if (query is AbstractQuery) return query.levelClass(columnIndex)
                    val c = query.dimensions!!.path.get(columnIndex)
                    val dataFrame = query.cuboid!!.cube!!.dataFrame
                    return dataFrame.getColumnClass(c)
                }
                columnIndex -= query.dimensions!!.path.size
            }
            query.aggregations.get(columnIndex).type
        } else {
            Any::class
        }
    }

    override fun getValueAt(path: Group?, column: String?): Any? {
        var columnIndex: Int? = columnIndex.getAddress(column!!)
        return if (columnIndex == null || columnIndex >= 0) {
            if (path == null) {
                println("QueryDataFrame: path is null")
            }
//            assert(path != null)
            if (includeIndex) {
                if (columnIndex!! < query.dimensions!!.path.size) {
                    if (query.dimensions != null) {
                        val c: Any? = query.dimensions!!.path.get(columnIndex)
                        columnIndex = query.dimensions!!.getIndex(c)
                    }
                    return if (path != null) {
                        path.getPath(columnIndex!!)
                    } else {
                        null
                    }
                }
                columnIndex -= query.dimensions!!.path.size
            }
            query.getValue(path, query.aggregations.get(columnIndex!!))
        } else {
            null
        }
    }

    override fun getColumn(column: String?): Series<Group?, Any?> {
        var columnIndex: Int = columnIndex.getAddress(column!!)
        if (includeIndex) {
            if (columnIndex < query.dimensions!!.path.size) {
                return DimensionSeries(column, columnIndex)
            }
            columnIndex -= query.dimensions!!.path.size
        }
        return AggregationSeries(query.aggregations.get(columnIndex), column)
    }

    @Suppress("UNCHECKED_CAST")
    override fun rows(): Iterable<Group> {
        return query.groups as Iterable<Group>
    }

    override fun columns(): Iterable<String?> {
        return columnIndex.keys()
    }

    override fun getRowKey(index: Int): Group? {
        @Suppress("UNCHECKED_CAST")
        val groups: List<Group> = query.groups as List<Group>
        return if (index >= 0 && index < groups.size) {
            groups[index]
        } else {
            null
        }
    }

    override fun getColumnKey(index: Int): String {
        return columnNames()[index]
    }

    override fun getRowAddress(row: Group?): Int {
        return rowIndex.getAddress(row!!)
    }

    override fun getColumnAddress(column: String?): Int {
        return columnIndex.getAddress(column!!)
    }

    override val rowCount: Int
        get() = query.groups!!.size
    override val columnCount: Int
        get() = if (includeIndex) {
            query.dimensions!!.path.size + query.aggregations.size
        } else {
            query.aggregations.size
        }

    /** The result with the values of the columns [rows] as the keys of its rows. */
    @Suppress("UNCHECKED_CAST")
    fun reindexRowsUsingColumns(vararg rows: String?): DataFrame<MultiKey, String?, Any> {
        return ReIndexedDataFrame<MultiKey, String?, Any, Group, String>(this as DataFrame<Group, String, Any>, object : ReIndexRecipe<MultiKey, String?> {
            override fun buildRowIndex(): UniqueIndex<MultiKey> {
                var r = 0
                val keys: Array<MultiKey?> = arrayOfNulls<MultiKey>(rowCount)
                for (row in rows()) {
                    val values = arrayOfNulls<Any>(rows.size)
                    var c = 0
                    for (column in rows) {
                        values[c++] = getValueAt(row, column)
                    }
                    val key = MultiKey(*values)
                    keys[r++] = key
                }
                return DefaultUniqueIndex<MultiKey>(*keys.requireNoNulls())
            }

            override fun buildColumnIndex(): UniqueIndex<String?> {
                return columnIndex
            }
        })
    }

    private inner class DimensionSeries(column: String, columnIndex: Int) :
        AbstractSeries<Group?, Any?>() {
        private val column: String
        private val columnIndex: Int
        override val name: Any
            get() = column
        override val type: KClass<out Any>
            get() = getColumnClass(column)

        override operator fun get(key: Group?): Any? {
            return if (key != null) {
                key.getPath(columnIndex)
            } else {
                null
            }
        }

        override fun getKey(i: Int): Group? {
            return getRowKey(i)
        }

        override fun size(): Int {
            return rowCount
        }

        override fun getAddress(key: Group?): Int {
            return getRowAddress(key)
        }

        override fun keys(): Iterable<Group> {
            return rows()
        }

        init {
            this.column = column
            this.columnIndex = columnIndex
        }
    }

    private inner class AggregationSeries(aggregation: Aggregation<Any?>, column: String) : AbstractSeries<Group?, Any?>() {
        private val aggregation: Aggregation<Any?>
        private val column: String
        override val name: Any
            get() = column
        override val type: KClass<out Any>
            get() = aggregation.type

        override operator fun get(key: Group?): Any? {
            return query.getValue(key, aggregation)
        }

        override fun getKey(i: Int): Group? {
            return getRowKey(i)
        }

        override fun size(): Int {
            return rowCount
        }

        override fun getAddress(key: Group?): Int {
            return getRowAddress(key)
        }

        override fun keys(): Iterable<Group> {
            return rows()
        }

        init {
            this.aggregation = aggregation
            this.column = column
        }
    }

    init {
        this.query = query
        this.includeIndex = includeIndex
        query.addWeakQueryListener(queryListener)
    }
}