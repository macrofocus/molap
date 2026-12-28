/*
 * Copyright (c) 2019 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/**
 * A column to sort the rows by, with the order and the comparator of its values.
 *
 * @author Luc Girardin
 */
interface SortKey<Column> {
    /** The column whose values the rows are sorted by. */
    val column: Column
    /** Whether the values ascend or descend. */
    val sortOrder: SortOrder
    /** The order of the values, before the [sortOrder] is applied. */
    val comparator: Comparator<Any?>
    /** Compares two rows of the [dataFrame] by their values in the [column], in the [sortOrder]. */
    fun <Row> compare(dataFrame: DataFrame<Row, Column, *>, o1: Row, o2: Row): Int
}