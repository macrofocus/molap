/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** The high product of the platforms without an instruction for it, against that of the JVM. */
class MultiplyHighTest {
    private fun check(x: Long, y: Long) = assertEquals(Math.multiplyHigh(x, y), multiplyHighOfUnsigned(x, y), "$x * $y")

    @Test
    fun asTheJvm() {
        val edges = listOf(0L, 1L, -1L, 2L, -2L, 0xFFFFFFFFL, 0x100000000L, -0x100000000L, Long.MAX_VALUE, Long.MIN_VALUE, Long.MIN_VALUE + 1)
        for (x in edges) for (y in edges) check(x, y)
        val random = Random(42)
        repeat(1_000_000) { check(random.nextLong(), random.nextLong()) }
    }
}
