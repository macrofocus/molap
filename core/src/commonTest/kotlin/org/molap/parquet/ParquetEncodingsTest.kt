/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteBuilder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ParquetEncodingsTest {
    /** The RLE / bit-packed hybrid of every width, with runs and packed groups, read back as written. */
    @Test
    fun hybridRoundTrips() {
        val random = Random(7)
        for (width in 1..32) {
            val max = if (width == 32) Int.MAX_VALUE else (1 shl width) - 1
            for (count in listOf(1, 7, 8, 9, 100, 1000)) {
                // Runs of a repeated value between random ones, the largest value of the width included
                val values = IntArray(count)
                var i = 0
                while (i < count) {
                    val run = if (random.nextInt(3) == 0) random.nextInt(1, 20) else 1
                    val value = if (random.nextInt(10) == 0) max else random.nextInt(0, max) and max
                    for (k in i until minOf(count, i + run)) values[k] = value
                    i += run
                }
                val out = ByteBuilder()
                Hybrid.encode(values, count, width, out)
                val bytes = out.toByteArray()
                val decoded = IntArray(count + 2)
                val end = Hybrid.decode(bytes, 0, bytes.size, width, count, decoded, 2)
                assertContentEquals(values, decoded.copyOfRange(2, count + 2), "width $width, count $count")
                assertEquals(bytes.size, end, "width $width, count $count: all the bytes read")
            }
        }
    }
}
