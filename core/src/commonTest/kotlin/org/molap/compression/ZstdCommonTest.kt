/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/** zstd both ways on every platform (the zstd command line reads what is written in ZstdTest, on the JVM). */
class ZstdCommonTest {
    private fun text(size: Int): ByteArray {
        val words = "the of and to in is that for it as was with be by on not he this are or his from at which".split(' ')
        val random = Random(7)
        val sb = StringBuilder()
        while (sb.length < size) sb.append(words[random.nextInt(words.size)]).append(if (random.nextInt(10) == 0) ".\n" else " ")
        return sb.substring(0, size).encodeToByteArray()
    }

    /** A column of little-endian doubles taking a few hundred values, as in the PLAIN pages of Parquet files. */
    private fun doubles(count: Int): ByteArray {
        val random = Random(8)
        val bytes = ByteArray(count * 8)
        for (i in 0 until count) {
            val bits = (20.0 + random.nextInt(500) / 100.0).toRawBits()
            for (k in 0 until 8) bytes[8 * i + k] = (bits ushr (8 * k)).toByte()
        }
        return bytes
    }

    @Test
    fun roundTrips() {
        val inputs = mapOf(
            "empty" to ByteArray(0),
            "one" to byteArrayOf(42),
            "short" to text(100),
            "text" to text(150_000),
            "doubles" to doubles(30_000),
            "run" to ByteArray(140_000) { if (it < 135_000) 0 else it.toByte() },
            "random" to Random(9).nextBytes(20_000),
        )
        for ((name, input) in inputs) {
            for (level in listOf(1, 3, 5, 8)) {
                val compressed = Zstd.compress(input, level = level)
                assertContentEquals(input, Zstd.decompress(compressed, size = input.size), "$name at $level")
                if (name == "text" || name == "doubles" || name == "run") assertTrue(compressed.size < input.size / 2, "$name at $level: ${compressed.size} bytes")
            }
        }
    }
}
