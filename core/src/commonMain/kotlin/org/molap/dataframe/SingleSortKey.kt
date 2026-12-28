/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.collection.UniversalComparator

/**
 * Sorts the rows by the values of a column, compared by [UniversalComparator] unless another comparator is given.
 *
 * @author Luc Girardin
 */
class SingleSortKey<Column> : SortKey<Column> {
    override val column: Column
    override val sortOrder: SortOrder
    override var comparator: Comparator<Any?>

    constructor(column: Column, sortOrder: SortOrder) {
        this.column = column
        this.sortOrder = sortOrder
        comparator = UniversalComparator()
    }

    constructor(column: Column, sortOrder: SortOrder, comparator: Comparator<Any?>) {
        this.column = column
        this.sortOrder = sortOrder
        this.comparator = comparator
    }

    override fun <Row> compare(
        dataFrame: DataFrame<Row, Column, *>,
        o1: Row,
        o2: Row
    ): Int {
        return if (sortOrder != SortOrder.UNSORTED) {
            val v1 = dataFrame.getValueAt(o1, column)
            val v2 = dataFrame.getValueAt(o2, column)
            val compare: Int = comparator.compare(v1, v2)
            if (sortOrder == SortOrder.ASCENDING) {
                compare
            } else {
                -compare
            }
        } else {
            -2
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false

        other as SingleSortKey<*>

        if (column != other.column) return false
        if (sortOrder != other.sortOrder) return false
        if (comparator != other.comparator) return false

        return true
    }

    override fun hashCode(): Int {
        var result = column?.hashCode() ?: 0
        result = 31 * result + sortOrder.hashCode()
        result = 31 * result + comparator.hashCode()
        return result
    }
}