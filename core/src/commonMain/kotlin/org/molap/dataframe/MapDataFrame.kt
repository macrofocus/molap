/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.DefaultUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * A data frame over a map of objects: its keys are those of the rows, and its columns are computed from the objects.
 *
 * @author Luc Girardin
 */
class MapDataFrame<R,M,C,V>(private val map: Map<R,M>, private val columns: Map<C,Column<M,V>>) : AbstractDataFrame<R,C,Any?>() {
    override val isStill: Boolean get() = true

    override fun getColumnClass(column: C): KClass<*> {
        return columns[column]!!.type
    }

    override fun getValueAt(row: R, column: C): V {
        return columns[column]!!.values(map[row]!!)
    }

    override val rowIndex: UniqueIndex<R> = DefaultUniqueIndex(map.keys, true)

    override val columnIndex: UniqueIndex<C> = DefaultUniqueIndex(columns.keys, true)

    override fun getRowClass(row: R): KClass<*>? {
        return Any::class
    }}
