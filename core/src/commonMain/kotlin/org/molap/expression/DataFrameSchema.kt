/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import org.molap.dataframe.DataFrame
import kotlin.reflect.KClass

/**
 * Adapts the columns of a [DataFrame] to a [Schema]. A field name refers to the column whose key's `toString()` or
 * whose column name equals it.
 *
 * @author Luc Girardin
 */
class DataFrameSchema<R, C, V>(val dataFrame: DataFrame<R, C, V>) : Schema {
    private var keys: Map<String, C> = emptyMap()
    private var indexedColumnCount = -1

    /** Whether it is used for one computation only, over which the types of the columns do not change: they are then asked once. */
    internal var isSettled = false

    /** Returns the column key referenced by [field], or null if there is none. */
    fun getColumnKey(field: String): C? {
        if (indexedColumnCount != dataFrame.columnCount) {
            reindex()
        }
        keys[field]?.let { return it }
        // the columns may have been renamed or replaced since the last lookup
        reindex()
        return keys[field]
    }

    private fun reindex() {
        val map = LinkedHashMap<String, C>()
        val columns = dataFrame.columns().toList()
        for (column in columns) {
            val _ = map.getOrPut(column.toString()) { column }
        }
        for (column in columns) {
            val name = try {
                dataFrame.getColumnName(column)
            } catch (e: Exception) {
                null
            }
            if (name != null) {
                val _ = map.getOrPut(name) { column }
            }
        }
        keys = map
        indexedColumnCount = columns.size
    }

    override fun getColumnType(field: String): KClass<*> {
        val key = getColumnKey(field) ?: return Any::class
        return dataFrame.getColumnClass(key)
    }
}

/**
 * Adapts the row [rowKey] of the data frame described by [schema] to a [Tuple].
 *
 * @author Luc Girardin
 */
class DataFrameTuple<R, C, V>(override val schema: DataFrameSchema<R, C, V>, val rowKey: R) : Tuple {
    constructor(dataFrame: DataFrame<R, C, V>, rowKey: R) : this(DataFrameSchema(dataFrame), rowKey)

    override val row: Int
        get() = schema.dataFrame.getRowAddress(rowKey)

    override fun get(field: String): Any? {
        val key = schema.getColumnKey(field) ?: throw IllegalArgumentException("Unknown field: $field")
        return schema.dataFrame.getValueAt(rowKey, key)
    }
}
