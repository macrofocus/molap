/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/** A data frame over the list, a view: its rows are the elements, its columns computed from them. */
fun <R> List<R>.toDataFrame(columns: Map<String,Column<R,Any?>>): DataFrame<R,String,Any?> {
    return ListDataFrame(this, columns)
}

/** A data frame over the list, a view: its rows are the elements, its columns computed from them. */
inline fun <reified R> List<R>.toDataFrame(vararg columns: Pair<String,Column<R,Any?>>): DataFrame<R,String,Any?> {
    return toDataFrame(mapOf(*columns))
}

/** A data frame over the list, a view: its rows are the elements, its columns those that the [block] defines. */
inline fun <reified R,C> List<R>.toDataFrame(block: ListDataFrameBuilder<R,C>.() -> Unit): DataFrame<R,C,Any?> {
    val builder = ListDataFrameBuilder<R,C>(this)
    builder.block()
    return builder.build()
}

/**
 * A data frame over the map, a view: its rows are the keys, its columns those that the [block] defines from the
 * objects.
 */
inline fun <reified R,M,C> Map<R,M>.toDataFrame(block: MapDataFrameBuilder<R,M,C>.() -> Unit): DataFrame<R,C,Any?> {
    val builder = MapDataFrameBuilder<R,M,C>(this)
    builder.block()
    return builder.build()
}


/**
 * A [ColumnStoreDataFrame] of the elements of the list, a column per [columns] (its values computed once from each
 * element, unboxed where the class of the column allows), its rows numbered from 0: the list copied, as Kotlin
 * DataFrame's `toDataFrame`, rather than viewed as by [toDataFrame].
 */
fun <T, C> List<T>.toColumnStore(vararg columns: Pair<C, Column<T, Any?>>): ColumnStoreDataFrame<Int, C> {
    val n = size
    return ColumnStoreDataFrame(
        org.molap.index.IntegerRangeUniqueIndex(0, n - 1),
        columns.map { (key, column) ->
            val builder = DataColumnBuilder(column.type, n)
            for (element in this) builder.add(column.values(element))
            key to builder.build()
        },
    )
}
