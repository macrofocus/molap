/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

/**
 * MD5 (RFC 1321) in common code, to check files against the checksums published with them (as those of the grids of a
 * deformation model), where java.security is not: not to protect anything, MD5 being broken for that.
 *
 * @author Luc Girardin
 */
object Md5 {
    private val S = intArrayOf(
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
        5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
        4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
        6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    )

    /** floor(abs(sin(i + 1)) × 2³²), as the RFC tabulates it. */
    private val K = IntArray(64) { i -> (kotlin.math.abs(kotlin.math.sin((i + 1).toDouble())) * 4294967296.0).toLong().toInt() }

    /** The digest (16 bytes) of [length] bytes of [bytes] from [offset]. */
    fun digest(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): ByteArray {
        require(offset >= 0 && length >= 0 && offset + length <= bytes.size) { "Bytes $offset until ${offset + length} of ${bytes.size}" }
        var a0 = 0x67452301
        var b0 = 0xefcdab89.toInt()
        var c0 = 0x98badcfe.toInt()
        var d0 = 0x10325476
        // the message, a 1 bit, zeros to 56 bytes modulo 64, then its length in bits (little-endian)
        val total = ((length + 8) / 64 + 1) * 64
        val tail = ByteArray(total - (length / 64) * 64)
        val tailStart = (length / 64) * 64
        bytes.copyInto(tail, 0, offset + tailStart, offset + length)
        tail[length - tailStart] = 0x80.toByte()
        val bits = length.toLong() * 8
        for (k in 0 until 8) tail[tail.size - 8 + k] = (bits ushr (8 * k)).toByte()
        val m = IntArray(16)
        for (block in 0 until total / 64) {
            val start = block * 64
            for (j in 0 until 16) {
                var w = 0
                for (k in 0 until 4) {
                    val i = start + 4 * j + k
                    val b = if (i < tailStart) bytes[offset + i] else tail[i - tailStart]
                    w = w or ((b.toInt() and 0xFF) shl (8 * k))
                }
                m[j] = w
            }
            var a = a0; var b = b0; var c = c0; var d = d0
            for (i in 0 until 64) {
                val f: Int
                val g: Int
                when (i / 16) {
                    0 -> { f = (b and c) or (b.inv() and d); g = i }
                    1 -> { f = (d and b) or (d.inv() and c); g = (5 * i + 1) % 16 }
                    2 -> { f = b xor c xor d; g = (3 * i + 5) % 16 }
                    else -> { f = c xor (b or d.inv()); g = (7 * i) % 16 }
                }
                val rotated = a + f + K[i] + m[g]
                a = d; d = c; c = b
                b += (rotated shl S[i]) or (rotated ushr (32 - S[i]))
            }
            a0 += a; b0 += b; c0 += c; d0 += d
        }
        val out = ByteArray(16)
        for ((n, v) in intArrayOf(a0, b0, c0, d0).withIndex()) for (k in 0 until 4) out[4 * n + k] = (v ushr (8 * k)).toByte()
        return out
    }

    /** The digest of the bytes in lower-case hexadecimal (32 characters), as checksums are published. */
    fun hex(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): String =
        digest(bytes, offset, length).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
}
