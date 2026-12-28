/*
 * Copyright (c) 2015 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset


/**
 * Computes the value of the bins of a [Group] from their rows, by adding and removing one at a time.
 *
 * @author Luc Girardin
 */
interface Reducer<Row, Bin> {
    /** Adds the [row] to the value of its [bin] in [sums]; returns the new value. */
    fun add(sums: MutableMap<Bin, Double>, bin: Bin, row: Row): Double
    /** Removes the [row] from the value of its [bin] in [sums]; returns the new value. */
    fun remove(sums: MutableMap<Bin, Double>, bin: Bin, row: Row): Double
    /** What the [row] adds to its bin, null for nothing. */
    fun getNumber(row: Row): Number?
}