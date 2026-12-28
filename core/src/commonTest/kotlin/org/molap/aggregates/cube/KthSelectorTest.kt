/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class KthSelectorTest {
    @Test
    fun selectsTheKthSmallestValue() {
        val random = Random(3)
        for (size in listOf(1, 5, 15, 16, 100, 572)) {
            val values = DoubleArray(size) { random.nextDouble() * 1000 }
            val sorted = values.sortedArray()
            for (k in listOf(0, size / 4, size / 2, size - 1)) {
                assertEquals(sorted[k], KthSelector().select(values.copyOf(), null, k), "k = $k of $size values")
            }
        }
    }
}
