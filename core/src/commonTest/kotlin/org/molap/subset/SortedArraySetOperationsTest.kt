/*
 * Copyright (c) 2021 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import kotlin.test.Test
import kotlin.test.assertTrue

class SortedArraySetOperationsTest {
    @Test
    fun testDiff1() {
        val indices = intArrayOf(3, 4, 6, 9)
        val expected = intArrayOf(0, 1, 2, 5, 7, 8)
        assertTrue(expected.contentEquals(SortedArraySetOperations.diffSortedTIntList(10, indices)))
        assertTrue(expected.contentEquals(SortedArraySetOperations.diffSortedTIntArrays(10, indices)))
    }

    @Test
    fun testDiff2() {
        val indices = intArrayOf(3, 4, 6)
        val expected = intArrayOf(0, 1, 2, 5, 7, 8, 9)
        assertTrue(expected.contentEquals(SortedArraySetOperations.diffSortedTIntList(10, indices)))
        assertTrue(expected.contentEquals(SortedArraySetOperations.diffSortedTIntArrays(10, indices)))
    }

    @Test
    fun testDiff3() {
        val oldIndices = intArrayOf(3, 4, 5)
        val newIndices = intArrayOf(3)
        val filtered = SortedArraySetOperations.diffSortedTIntList(oldIndices, newIndices)
        val unfiltered = SortedArraySetOperations.diffSortedTIntList(newIndices, oldIndices)
        assertTrue(intArrayOf(4, 5).contentEquals(filtered))
        assertTrue(intArrayOf().contentEquals(unfiltered))
    }

    @Test
    fun testDiff4() {
        val oldIndices = intArrayOf(4, 5)
        val newIndices = intArrayOf(3)
        val filtered = SortedArraySetOperations.diffSortedTIntList(oldIndices, newIndices)
        val unfiltered = SortedArraySetOperations.diffSortedTIntList(newIndices, oldIndices)
        assertTrue(intArrayOf(4, 5).contentEquals(filtered))
        assertTrue(intArrayOf(3).contentEquals(unfiltered))
    }
}
