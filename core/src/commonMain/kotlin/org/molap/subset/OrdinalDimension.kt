/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

/**
 * The filter of a column by a range of its values.
 *
 * @author Luc Girardin
 */
interface OrdinalDimension<Row, C, V> : Dimension<Row> {
    /** The value of the [row] in the column. */
    fun getValue(row: Row): V
    /** The limit that the range starts from, null without a range. */
    val from: V?
    /** The limit that the range ends at, null without a range. */
    val to: V?

    /**
     * Keeps the rows whose value lies from [from] to [to], both included, or when [from] is greater, those outside: above
     * [from] or below [to]. A column of no one type (Any) may hold numbers and texts, and a limit be one or the other
     * ([RangeOrder]). A list, a map or an array is taken by its text ([RangeOrder.placeOf]), also as a limit. A row without a
     * value (null, NaN) is in no range.
     */
    fun filterRange(from: V, to: V)

    /**
     * As [filterRange] with [from] below [to], the least and the greatest values that there are when the range goes to one of
     * the ends: also beyond [from] when it [isOpenBelow], and beyond [to] when it [isOpenAbove]. A value that comes to be there
     * (live data) is in the range at once, where it was filtered out, and deselected, until the range was set again.
     */
    fun filterRange(from: V, to: V, isOpenBelow: Boolean, isOpenAbove: Boolean) = filterRange(from, to)

    /** Whether the range goes beyond [from], or beyond [to], as it was last set. */
    val isOpenBelow: Boolean get() = false
    /** Whether the range goes beyond [to], as it was last set. */
    val isOpenAbove: Boolean get() = false

    /**
     * Keeps the rows with any value but [value] (and those equal to it, as 1.0 to 1), the range outside of it: that from the
     * value to itself keeps it alone. [to] is the value then, and [from] a limit just above it, not a value of the column.
     */
    fun filterOut(value: V & Any)
    /** Whether the column is filtered. */
    val isActive: Boolean
}