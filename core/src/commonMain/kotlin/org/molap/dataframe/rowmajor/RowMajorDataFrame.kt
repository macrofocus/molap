/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe.rowmajor

import org.molap.dataframe.MutableDataFrame
import kotlin.reflect.KClass

/**
 * A data frame whose rows are objects that can be added, replaced and removed, and found by a [Query].
 *
 * @author Luc Girardin
 */
interface RowMajorDataFrame<R, C, V> : MutableDataFrame<R, C, V> {
    /** Adds the [row] at the end. */
    fun addRow(row: R)
    /** Puts [newRow] in the place of [oldRow]. */
    fun replaceRow(oldRow: R, newRow: R)
    /** Inserts the [row] at the position [i], from 0. */
    fun addRow(i: Int, row: R)
    /** Inserts the [row] before the row [insertionPoint]. */
    fun addBeforeRow(insertionPoint: R, row: R)
    /** Inserts the [row] after the row [insertionPoint]. */
    fun addAfterRow(insertionPoint: R, row: R)
    /** Removes the [row]. */
    fun remove(row: R)
    /** The rows that match the [query]. */
    fun retrieve(query: Query<R, C, V>): List<R>
    /** Makes the queries for [retrieve]. */
    val queryBuilder: QueryBuilder<R, C, V>?

    /** A column that reads its value from the object of a row. */
    interface Column<R, V> {
        /** The class of the values. */
        val type: KClass<*>

        /** The value of the [row]. */
        fun getValue(row: R): V
    }

    /** Makes the queries to [retrieve] rows with. */
    interface QueryBuilder<R, C, V> {
        /** The rows whose value in the [column] is [value], or is missing if that is null. */
        fun equal(column: C, value: V): Query<R, C, V>?
        /** The rows whose value in the [column] is below [value]. */
        fun smallerThan(column: C, value: V): Query<R, C, V>?
        /** The rows whose value in the [column] is [value] or below. */
        fun smallerThanOrEqualTo(column: C, value: V): Query<R, C, V>?
        /** The rows whose value in the [column] is above [value]. */
        fun greaterThan(column: C, value: V): Query<R, C, V>?
        /** The rows whose value in the [column] is [value] or above. */
        fun greaterThanOrEqualTo(column: C, value: V): Query<R, C, V>?
        /**
         * The rows whose interval from the column [start1] to the column [end1] overlaps that from [start2] to [end2].
         */
        fun overlap(start1: C, end1: C, start2: V, end2: V): Query<R, C, V>?
        /** The rows that match both queries. */
        fun and(q1: Query<R, C, V>, q2: Query<R, C, V>): Query<R, C, V>?
        /** The rows that match either of the queries. */
        fun or(q1: Query<R, C, V>, q2: Query<R, C, V>): Query<R, C, V>?
    }

    /** A condition on the values of a row, which can be combined with others. */
    interface Query<R, C, V> {
        /** Whether the [row] matches the query. */
        fun matches(row: R): Boolean
        /** The rows that match this query, and whose value in the [column] is [value]. */
        fun equal(column: C, value: V): Query<R, C, V>?
        /** The rows that match this query, and whose value in the [column] is below [value]. */
        fun smallerThan(column: C, value: V): Query<R, C, V>?
        /** The rows that match this query, and whose value in the [column] is [value] or below. */
        fun smallerThanOrEqualTo(column: C, value: V): Query<R, C, V>?
        /** The rows that match this query, and whose value in the [column] is above [value]. */
        fun greaterThan(column: C, value: V): Query<R, C, V>?
        /** The rows that match this query, and whose value in the [column] is [value] or above. */
        fun greaterThanOrEqualTo(column: C, value: V): Query<R, C, V>?
        /** The rows that match this query and the other one. */
        fun and(query: Query<R, C, V>): Query<R, C, V>?
        /** The rows that match this query or the other one. */
        fun or(query: Query<R, C, V>): Query<R, C, V>?
    }
}
