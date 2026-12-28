/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * Written after Snappy, Copyright 2011, Google Inc. (BSD licence):
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.compression

/**
 * Compresses and decompresses raw Snappy data (the block format of https://github.com/google/snappy/blob/main/format_description.txt,
 * as in the pages of Parquet files, not the framing format) in common code.
 *
 * The compressor is the reference one, whose output it matches within a fraction of a percent: fragments of 64 KB
 * compressed independently with a hash table of 4-byte strings (of 32K entries at most, as snappy 1.2), skipping faster
 * and faster through incompressible data. Corrupt data throws an IllegalArgumentException.
 */
object Snappy {
    /** Decompresses raw Snappy (the block format Parquet uses, not the framing format) of bytes[offset, offset + length). */
    fun decompress(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): ByteArray {
        checkRange(bytes, offset, length)
        val end = offset + length
        var ip = offset
        // The uncompressed length, a varint of at most 32 bits
        var size = 0L
        var shift = 0
        while (true) {
            if (ip >= end) throw IllegalArgumentException("Truncated Snappy data")
            val b = bytes[ip++].toInt() and 0xFF
            size = size or ((b and 0x7F).toLong() shl shift)
            if (b < 0x80) break
            shift += 7
            if (shift > 28) throw IllegalArgumentException("Invalid Snappy length")
        }
        // An element of 3 bytes gives 64 bytes at most: a larger length is corrupt, and is not allocated
        if (size > 0xFFFFFFFFL || size * 3 > (end - ip).toLong() * 64 || size > Int.MAX_VALUE - 8) {
            throw IllegalArgumentException("Invalid Snappy length: $size")
        }
        val out = ByteArray(size.toInt())
        var op = 0
        while (ip < end) {
            val tag = bytes[ip++].toInt() and 0xFF
            var len: Int
            val distance: Int
            when (tag and 3) {
                LITERAL -> {
                    len = tag ushr 2
                    if (len >= 60) {
                        // The length - 1 in the next 1 to 4 bytes
                        val n = len - 59
                        if (n > end - ip) throw IllegalArgumentException("Truncated Snappy data")
                        var value = 0
                        for (i in 0 until n) value = value or ((bytes[ip + i].toInt() and 0xFF) shl (8 * i))
                        ip += n
                        if (value < 0 || value >= out.size - op) throw IllegalArgumentException("Invalid Snappy literal")
                        len = value + 1
                    } else {
                        len++
                    }
                    if (len > end - ip) throw IllegalArgumentException("Truncated Snappy data")
                    if (len > out.size - op) throw IllegalArgumentException("Invalid Snappy literal")
                    if (len <= SHORT_COPY) {
                        for (i in 0 until len) out[op + i] = bytes[ip + i]
                    } else {
                        bytes.copyInto(out, op, ip, ip + len)
                    }
                    ip += len
                    op += len
                    continue
                }
                COPY_1 -> {
                    if (ip >= end) throw IllegalArgumentException("Truncated Snappy data")
                    len = 4 + ((tag ushr 2) and 7)
                    distance = ((tag ushr 5) shl 8) or (bytes[ip++].toInt() and 0xFF)
                }
                COPY_2 -> {
                    if (end - ip < 2) throw IllegalArgumentException("Truncated Snappy data")
                    len = (tag ushr 2) + 1
                    distance = (bytes[ip].toInt() and 0xFF) or ((bytes[ip + 1].toInt() and 0xFF) shl 8)
                    ip += 2
                }
                else -> {
                    if (end - ip < 4) throw IllegalArgumentException("Truncated Snappy data")
                    len = (tag ushr 2) + 1
                    distance = (bytes[ip].toInt() and 0xFF) or ((bytes[ip + 1].toInt() and 0xFF) shl 8) or
                        ((bytes[ip + 2].toInt() and 0xFF) shl 16) or (bytes[ip + 3].toInt() shl 24)
                    ip += 4
                }
            }
            if (distance <= 0 || distance > op) throw IllegalArgumentException("Invalid Snappy copy offset")
            if (len > out.size - op) throw IllegalArgumentException("Invalid Snappy copy length")
            var from = op - distance
            if (distance >= len) {
                out.copyInto(out, op, from, from + len)
                op += len
            } else {
                // Overlapping: a repeated pattern
                val to = op + len
                while (op < to) out[op++] = out[from++]
            }
        }
        if (op != out.size) throw IllegalArgumentException("Truncated Snappy data")
        return out
    }

    /** Compresses to raw Snappy, compatible with the reference implementation. */
    fun compress(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): ByteArray {
        checkRange(bytes, offset, length)
        val out = ByteArray(32 + length + length / 6)
        var op = 0
        var n = length
        while (n >= 0x80) {
            out[op++] = (n or 0x80).toByte()
            n = n ushr 7
        }
        out[op++] = n.toByte()
        // The table of the largest fragment, the first, is cleared for each fragment
        val table = IntArray(tableSize(minOf(BLOCK_SIZE, length)))
        var p = offset
        val end = offset + length
        while (p < end) {
            val fragment = minOf(BLOCK_SIZE, end - p)
            val tableSize = tableSize(fragment)
            table.fill(0, 0, tableSize)
            op = compressFragment(bytes, p, fragment, out, op, table, 32 - (31 - tableSize.countLeadingZeroBits()))
            p += fragment
        }
        return out.copyOf(op)
    }

    /** Compresses input[start, start + length) into out from [op] with positions relative to [start] in [table]. */
    private fun compressFragment(input: ByteArray, start: Int, length: Int, out: ByteArray, op: Int, table: IntArray, shift: Int): Int {
        var o = op
        val end = start + length
        var nextEmit = start
        if (length >= INPUT_MARGIN) {
            val limit = end - INPUT_MARGIN
            var ip = start + 1
            var nextHash = hash(load32(input, ip), shift)
            while (true) {
                // Looks for a match of 4 bytes, skipping one more byte every 32 bytes without one
                var skip = 32
                var nextIp = ip
                var candidate: Int
                do {
                    ip = nextIp
                    val h = nextHash
                    val step = skip ushr 5
                    skip += step
                    nextIp = ip + step
                    if (nextIp > limit) return emitRemainder(input, nextEmit, end, out, o)
                    nextHash = hash(load32(input, nextIp), shift)
                    candidate = start + table[h]
                    table[h] = ip - start
                } while (load32(input, ip) != load32(input, candidate))
                o = emitLiteral(input, nextEmit, ip - nextEmit, out, o)
                // Then emits copies as long as the next position matches too
                var next: Int
                do {
                    val base = ip
                    var matched = 4
                    while (ip + matched < end && input[candidate + matched] == input[ip + matched]) matched++
                    ip += matched
                    o = emitCopy(out, o, base - candidate, matched)
                    nextEmit = ip
                    if (ip >= limit) return emitRemainder(input, nextEmit, end, out, o)
                    table[hash(load32(input, ip - 1), shift)] = ip - 1 - start
                    next = load32(input, ip)
                    val h = hash(next, shift)
                    candidate = start + table[h]
                    table[h] = ip - start
                } while (next == load32(input, candidate))
                ip++
                nextHash = hash(load32(input, ip), shift)
            }
        }
        return emitRemainder(input, nextEmit, end, out, o)
    }

    private fun tableSize(fragment: Int): Int {
        var size = 256
        while (size < MAX_TABLE_SIZE && size < fragment) size = size shl 1
        return size
    }

    private fun emitRemainder(input: ByteArray, from: Int, end: Int, out: ByteArray, op: Int): Int =
        if (from < end) emitLiteral(input, from, end - from, out, op) else op

    private fun emitLiteral(input: ByteArray, from: Int, length: Int, out: ByteArray, op: Int): Int {
        var o = op
        val n = length - 1
        if (n < 60) {
            out[o++] = (n shl 2).toByte()
        } else {
            val count = ((31 - n.countLeadingZeroBits()) shr 3) + 1
            out[o++] = ((59 + count) shl 2).toByte()
            for (i in 0 until count) out[o++] = (n ushr (8 * i)).toByte()
        }
        if (length <= SHORT_COPY) {
            for (i in 0 until length) out[o + i] = input[from + i]
        } else {
            input.copyInto(out, o, from, from + length)
        }
        return o + length
    }

    private fun emitCopy(out: ByteArray, op: Int, distance: Int, length: Int): Int {
        var o = op
        var len = length
        // Copies of 64 bytes, keeping at least 4 for the last one
        while (len >= 68) {
            o = emitCopyAtMost64(out, o, distance, 64)
            len -= 64
        }
        if (len > 64) {
            o = emitCopyAtMost64(out, o, distance, 60)
            len -= 60
        }
        return emitCopyAtMost64(out, o, distance, len)
    }

    private fun emitCopyAtMost64(out: ByteArray, op: Int, distance: Int, length: Int): Int {
        if (length < 12 && distance < 2048) {
            out[op] = (COPY_1 or ((length - 4) shl 2) or ((distance ushr 8) shl 5)).toByte()
            out[op + 1] = distance.toByte()
            return op + 2
        }
        out[op] = (COPY_2 or ((length - 1) shl 2)).toByte()
        out[op + 1] = distance.toByte()
        out[op + 2] = (distance ushr 8).toByte()
        return op + 3
    }

    private fun load32(b: ByteArray, p: Int): Int =
        (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or ((b[p + 2].toInt() and 0xFF) shl 16) or (b[p + 3].toInt() shl 24)

    private fun hash(bytes: Int, shift: Int): Int = (bytes * 0x1e35a7bd) ushr shift

    private fun checkRange(bytes: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset > bytes.size - length) {
            throw IndexOutOfBoundsException("Range [$offset, $offset + $length) out of bounds for length ${bytes.size}")
        }
    }

    /**
     * The length up to which literals are copied byte by byte: copyInto makes a subarray in JavaScript, much slower for
     * them, while byte loops would slow the copies down on the JVM and in Wasm.
     */
    private const val SHORT_COPY = 16

    private const val LITERAL = 0
    private const val COPY_1 = 1
    private const val COPY_2 = 2
    private const val BLOCK_SIZE = 1 shl 16
    private const val MAX_TABLE_SIZE = 1 shl 15
    private const val INPUT_MARGIN = 15
}
