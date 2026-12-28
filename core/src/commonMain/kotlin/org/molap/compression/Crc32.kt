/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

/**
 * The CRC-32 of zip and gzip (IEEE 802.3), eight bytes at a time (slicing-by-8).
 *
 * @author Luc Girardin
 */
object Crc32 {
    private val tables: Array<IntArray> = run {
        val first = IntArray(256) { n ->
            var c = n
            repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
            c
        }
        val tables = Array(8) { IntArray(256) }
        tables[0] = first
        for (k in 1 until 8) {
            for (n in 0 until 256) tables[k][n] = (tables[k - 1][n] ushr 8) xor first[tables[k - 1][n] and 0xff]
        }
        tables
    }

    /** The CRC-32 of bytes[offset, offset + length), continuing [crc] (0 to start). */
    fun update(crc: Int, bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Int {
        val t0 = tables[0]
        val t1 = tables[1]
        val t2 = tables[2]
        val t3 = tables[3]
        val t4 = tables[4]
        val t5 = tables[5]
        val t6 = tables[6]
        val t7 = tables[7]
        var c = crc.inv()
        var i = offset
        val end = offset + length
        while (end - i >= 8) {
            val a = c xor ((bytes[i].toInt() and 0xff) or ((bytes[i + 1].toInt() and 0xff) shl 8) or
                ((bytes[i + 2].toInt() and 0xff) shl 16) or ((bytes[i + 3].toInt() and 0xff) shl 24))
            c = t7[a and 0xff] xor t6[(a ushr 8) and 0xff] xor t5[(a ushr 16) and 0xff] xor t4[a ushr 24] xor
                t3[bytes[i + 4].toInt() and 0xff] xor t2[bytes[i + 5].toInt() and 0xff] xor
                t1[bytes[i + 6].toInt() and 0xff] xor t0[bytes[i + 7].toInt() and 0xff]
            i += 8
        }
        while (i < end) c = t0[(c xor bytes[i++].toInt()) and 0xff] xor (c ushr 8)
        return c.inv()
    }

    /** The CRC-32 of the bytes from [offset], [length] of them. */
    fun of(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Int = update(0, bytes, offset, length)
}
