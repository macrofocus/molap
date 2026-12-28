/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.DefaultUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * A data frame over a list of objects: these are the keys of its rows, and its columns are computed from them.
 *
 * @author Luc Girardin
 */
class ListDataFrame<R,C,V>(list: List<R>, private val columns: Map<C,Column<R,V>>) : AbstractDataFrame<R,C,Any?>() {
    override val isStill: Boolean get() = true

    override fun getColumnClass(column: C): KClass<*> {
        return columns[column]!!.type
    }

    override fun getValueAt(row: R, column: C): V {
        return columns[column]!!.values(row)
    }

    override val rowIndex: UniqueIndex<R> = DefaultUniqueIndex(list, true)

    override val columnIndex: UniqueIndex<C> = DefaultUniqueIndex(columns.keys, true)

    override fun getRowClass(row: R): KClass<*>? {
        return Any::class
    }}
