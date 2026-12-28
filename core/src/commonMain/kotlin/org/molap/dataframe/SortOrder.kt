/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/**
 * How the rows of a data frame are ordered by a column.
 *
 * @author Luc Girardin
 */
enum class SortOrder {
    /**
     * From the smallest value to the largest: 2, 3, 7.
     */
    ASCENDING,

    /**
     * From the largest value to the smallest: 7, 3, 2.
     */
    DESCENDING,

    /**
     * As the rows come: not sorted.
     */
    UNSORTED
}