/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteBuilder
import org.molap.io.LittleEndian

/** The number of bits needed for the values 0..[max]. */
internal fun bitWidth(max: Int): Int = if (max == 0) 0 else 32 - max.countLeadingZeroBits()

/**
 * A position in an array being decoded.
 *
 * @author Luc Girardin
 */
internal class ByteCursor(val bytes: ByteArray, var position: Int, val end: Int) {
    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            require(position < end) { "Truncated Parquet page" }
            val b = bytes[position++].toInt() and 0xff
            result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            require(shift < 70) { "Damaged Parquet varint" }
        }
    }

    fun zigzag(): Long {
        val n = varint()
        return (n ushr 1) xor -(n and 1)
    }

    fun int(): Int {
        require(position + 4 <= end) { "Truncated Parquet page" }
        return LittleEndian.int(bytes, position).also { position += 4 }
    }
}

/**
 * The RLE / bit-packing hybrid encoding of the definition and repetition levels, the dictionary indices and the
 * booleans (RLE): runs of a repeated value, and groups of 8 values packed on [bitWidth] bits.
 *
 * @author Luc Girardin
 */
internal object Hybrid {
    /** Decodes [count] values from bytes[position, end) into out[offset...]; returns the position after them. */
    fun decode(bytes: ByteArray, position: Int, end: Int, bitWidth: Int, count: Int, out: IntArray, offset: Int = 0): Int {
        val cursor = ByteCursor(bytes, position, end)
        var n = 0
        if (bitWidth == 0) {
            out.fill(0, offset, offset + count)
            return position
        }
        val byteWidth = (bitWidth + 7) / 8
        val mask = if (bitWidth == 32) -1 else (1 shl bitWidth) - 1
        while (n < count) {
            val header = cursor.varint()
            if (header and 1L == 0L) {
                // A run of the same value
                val run = (header ushr 1).toInt()
                require(cursor.position + byteWidth <= end) { "Truncated Parquet levels" }
                var value = 0
                for (i in 0 until byteWidth) value = value or ((bytes[cursor.position + i].toInt() and 0xff) shl (8 * i))
                cursor.position += byteWidth
                val take = minOf(run, count - n)
                out.fill(value, offset + n, offset + n + take)
                n += take
            } else {
                // Groups of 8 values packed on bitWidth bits, least significant bit first
                val groups = (header ushr 1).toInt()
                val values = groups * 8
                val byteCount = groups * bitWidth
                val available = minOf(byteCount, end - cursor.position)
                val take = minOf(values, count - n)
                require(take.toLong() * bitWidth <= available.toLong() * 8) { "Truncated Parquet levels" }
                // The bytes shifted into a buffer as they are needed (each value was read byte by byte)
                var p = cursor.position
                var buffer = 0L
                var bits = 0
                val last = cursor.position + available
                for (i in 0 until take) {
                    if (bits < bitWidth) {
                        // 4 bytes at once while there are, then byte by byte (bits < bitWidth <= 32: they fit)
                        if (p + 4 <= last) {
                            buffer = buffer or (LittleEndian.uint(bytes, p) shl bits)
                            p += 4
                            bits += 32
                        } else {
                            while (bits < bitWidth) {
                                buffer = buffer or ((bytes[p++].toLong() and 0xff) shl bits)
                                bits += 8
                            }
                        }
                    }
                    out[offset + n + i] = buffer.toInt() and mask
                    buffer = buffer ushr bitWidth
                    bits -= bitWidth
                }
                n += take
                cursor.position += available
            }
        }
        return cursor.position
    }

    /**
     * Where to start decoding [count] values from bytes[position, end) in about [parts] slices, each at the start of a
     * run: the pairs (first value, position of its run), so that the slices are decoded apart.
     */
    fun slices(bytes: ByteArray, position: Int, end: Int, bitWidth: Int, count: Int, parts: Int): List<IntArray> {
        val slices = ArrayList<IntArray>()
        val cursor = ByteCursor(bytes, position, end)
        val byteWidth = (bitWidth + 7) / 8
        val step = maxOf(1, count / parts)
        var n = 0
        var next = 0
        while (n < count && cursor.position < end) {
            if (n >= next) {
                slices.add(intArrayOf(n, cursor.position))
                next = n + step
            }
            val header = cursor.varint()
            if (header and 1L == 0L) {
                n += (header ushr 1).toInt()
                cursor.position += byteWidth
            } else {
                val groups = (header ushr 1).toInt()
                n += groups * 8
                cursor.position += minOf(groups * bitWidth, end - cursor.position)
            }
        }
        return slices
    }

    /** Encodes values[0, count) on [bitWidth] bits: runs of 8 or more equal values as runs, the others bit-packed. */
    fun encode(values: IntArray, count: Int, bitWidth: Int, out: ByteBuilder) {
        if (bitWidth == 0) {
            // Readers still expect a run
            if (count > 0) varint(out, count.toLong() shl 1)
            return
        }
        val byteWidth = (bitWidth + 7) / 8
        var i = 0
        while (i < count) {
            val run = runLength(values, i, count)
            if (run >= 8) {
                varint(out, run.toLong() shl 1)
                var v = values[i]
                repeat(byteWidth) { out.byte(v and 0xff); v = v ushr 8 }
                i += run
            } else {
                // Groups of 8, until a run of 8 or more starts at the beginning of a group
                val start = i
                var groups = 0
                while (i < count && (groups == 0 || !startsRun(values, i, count))) {
                    i = minOf(count, i + 8)
                    groups++
                }
                varint(out, (groups.toLong() shl 1) or 1L)
                // groups * 8 values of bitWidth bits: groups * bitWidth bytes, written into the builder's array
                val bytes = out.reserve(groups * bitWidth)
                var p = out.size
                for (g in 0 until groups) p = packGroup(values, start + g * 8, count, bitWidth, bytes, p)
                out.advance(p - out.size)
            }
        }
    }

    /**
     * The eight values from [from] on (0 from [count] on), of [bitWidth] bits each, into [bytes] from [at] on; the position
     * after them. A method of its own, called for each group: compiled within a page.
     */
    private fun packGroup(values: IntArray, from: Int, count: Int, bitWidth: Int, bytes: ByteArray, at: Int): Int {
        val mask = (1L shl bitWidth) - 1
        var p = at
        var buffer = 0L
        var bits = 0
        for (k in from until from + 8) {
            val v = if (k < count) values[k].toLong() and mask else 0L
            buffer = buffer or (v shl bits)
            bits += bitWidth
            while (bits >= 8) {
                bytes[p++] = buffer.toByte()
                buffer = buffer ushr 8
                bits -= 8
            }
        }
        return p
    }

    private fun runLength(values: IntArray, from: Int, count: Int): Int {
        val v = values[from]
        var i = from + 1
        while (i < count && values[i] == v) i++
        return i - from
    }

    /** Whether eight equal values or more start at [from]. */
    private fun startsRun(values: IntArray, from: Int, count: Int): Boolean {
        if (count - from < 8) return false
        val v = values[from]
        for (i in from + 1 until from + 8) if (values[i] != v) return false
        return true
    }

    fun varint(out: ByteBuilder, value: Long) {
        var n = value
        while (n and 0x7fL.inv() != 0L) {
            out.byte(((n and 0x7f) or 0x80).toInt())
            n = n ushr 7
        }
        out.byte(n.toInt())
    }
}

/**
 * DELTA_BINARY_PACKED: blocks of deltas from a minimum, in miniblocks packed on their own bit width.
 *
 * @author Luc Girardin
 */
internal object DeltaBinaryPacked {
    /** Decodes the values (INT32 or INT64, as longs) at the cursor; returns them, the cursor after them. */
    fun decode(cursor: ByteCursor, expected: Int = -1): LongArray {
        val blockSize = cursor.varint().toInt()
        val miniblocks = cursor.varint().toInt()
        val total = cursor.varint().toInt()
        require(blockSize > 0 && miniblocks > 0 && blockSize % miniblocks == 0 && total >= 0) { "Damaged DELTA_BINARY_PACKED header" }
        val perMiniblock = blockSize / miniblocks
        val out = LongArray(if (expected >= 0) maxOf(expected, total) else total)
        if (total == 0) return out
        var previous = cursor.zigzag()
        out[0] = previous
        var n = 1
        val widths = IntArray(miniblocks)
        while (n < total) {
            val minDelta = cursor.zigzag()
            for (i in 0 until miniblocks) {
                require(cursor.position < cursor.end) { "Truncated DELTA_BINARY_PACKED data" }
                widths[i] = cursor.bytes[cursor.position++].toInt() and 0xff
            }
            for (i in 0 until miniblocks) {
                if (n >= total) break
                val width = widths[i]
                require(width <= 64) { "Damaged DELTA_BINARY_PACKED bit width" }
                var bit = cursor.position.toLong() * 8
                val take = minOf(perMiniblock, total - n)
                for (k in 0 until take) {
                    val delta = if (width == 0) 0L else readBits64(cursor.bytes, bit, width, cursor.end)
                    bit += width
                    previous += minDelta + delta
                    out[n++] = previous
                }
                cursor.position += perMiniblock * width / 8
            }
        }
        return out
    }

    private fun readBits64(bytes: ByteArray, bitPosition: Long, width: Int, end: Int): Long {
        var byteIndex = (bitPosition ushr 3).toInt()
        val shift = (bitPosition and 7).toInt()
        var low = 0L
        var got = 0
        // Up to 64 + 7 bits: gather into a long, then the remaining high bits
        while (got < 64 && got < width + shift) {
            val b = if (byteIndex < end) bytes[byteIndex].toLong() and 0xff else 0L
            low = low or (b shl got)
            got += 8
            byteIndex++
        }
        var value = low ushr shift
        if (width + shift > 64) {
            val b = if (byteIndex < end) bytes[byteIndex].toLong() and 0xff else 0L
            value = value or (b shl (64 - shift))
        }
        return if (width == 64) value else value and ((1L shl width) - 1)
    }

    /**
     * Encodes values[0, count) with blocks of 128 values in 4 miniblocks, as parquet-java does. The deltas of [int32]
     * values are computed in 32 bits, with wraparound, as the readers of INT32 columns expect them.
     */
    fun encode(values: LongArray, count: Int, out: ByteBuilder, int32: Boolean = false) {
        val blockSize = 128
        val miniblocks = 4
        val perMiniblock = blockSize / miniblocks
        Hybrid.varint(out, blockSize.toLong())
        Hybrid.varint(out, miniblocks.toLong())
        Hybrid.varint(out, count.toLong())
        if (count == 0) {
            Hybrid.varint(out, 0)
            return
        }
        zigzag(out, values[0])
        val deltas = LongArray(blockSize)
        var i = 1
        while (i < count) {
            val n = minOf(blockSize, count - i)
            var minDelta = Long.MAX_VALUE
            for (k in 0 until n) {
                deltas[k] = if (int32) (values[i + k].toInt() - values[i + k - 1].toInt()).toLong() else values[i + k] - values[i + k - 1]
                if (deltas[k] < minDelta) minDelta = deltas[k]
            }
            zigzag(out, minDelta)
            // The deltas from the minimum, unsigned (on 32 bits for INT32)
            for (k in 0 until n) deltas[k] = if (int32) (deltas[k] - minDelta) and 0xffffffffL else deltas[k] - minDelta
            val widths = IntArray(miniblocks)
            for (m in 0 until miniblocks) {
                var max = 0L
                for (k in m * perMiniblock until minOf(n, (m + 1) * perMiniblock)) max = max or deltas[k]
                widths[m] = if (m * perMiniblock < n) 64 - max.countLeadingZeroBits() else 0
            }
            for (m in 0 until miniblocks) out.byte(widths[m])
            for (m in 0 until miniblocks) {
                if (m * perMiniblock >= n) break
                val width = widths[m]
                var buffer = 0L
                var bits = 0
                for (k in m * perMiniblock until (m + 1) * perMiniblock) {
                    val v = if (k < n) deltas[k] else 0L
                    // Write v on width bits, least significant first, through the 64-bit buffer
                    var remaining = width
                    var value = v
                    while (remaining > 0) {
                        val space = 64 - bits
                        val take = minOf(space, remaining)
                        val part = if (take == 64) value else value and ((1L shl take) - 1)
                        buffer = buffer or (part shl bits)
                        bits += take
                        remaining -= take
                        value = if (take == 64) 0 else value ushr take
                        while (bits >= 8) {
                            out.byte((buffer and 0xff).toInt())
                            buffer = buffer ushr 8
                            bits -= 8
                        }
                    }
                }
            }
            i += n
        }
    }

    private fun zigzag(out: ByteBuilder, value: Long) = Hybrid.varint(out, (value shl 1) xor (value shr 63))
}

/**
 * The values of a page as decoded from its encoding, before the definition levels place them in the rows.
 *
 * @author Luc Girardin
 */
internal object Plain {
    fun ints(bytes: ByteArray, position: Int, count: Int, out: IntArray, offset: Int) {
        require(position + count.toLong() * 4 <= bytes.size) { "Truncated Parquet page" }
        plainInts(bytes, position, count, out, offset)
    }

    /** As [ints], byte by byte (the platforms without a faster way). */
    fun intsBytewise(bytes: ByteArray, position: Int, count: Int, out: IntArray, offset: Int) {
        var p = position
        for (i in 0 until count) {
            out[offset + i] = LittleEndian.int(bytes, p)
            p += 4
        }
    }

    fun longs(bytes: ByteArray, position: Int, count: Int, out: LongArray, offset: Int) {
        require(position + count.toLong() * 8 <= bytes.size) { "Truncated Parquet page" }
        plainLongs(bytes, position, count, out, offset)
    }

    /** As [longs], byte by byte (the platforms without a faster way). */
    fun longsBytewise(bytes: ByteArray, position: Int, count: Int, out: LongArray, offset: Int) {
        var p = position
        for (i in 0 until count) {
            out[offset + i] = LittleEndian.long(bytes, p)
            p += 8
        }
    }

    fun floats(bytes: ByteArray, position: Int, count: Int, out: FloatArray, offset: Int) {
        require(position + count.toLong() * 4 <= bytes.size) { "Truncated Parquet page" }
        plainFloats(bytes, position, count, out, offset)
    }

    /** As [floats], byte by byte (the platforms without a faster way). */
    fun floatsBytewise(bytes: ByteArray, position: Int, count: Int, out: FloatArray, offset: Int) {
        var p = position
        for (i in 0 until count) {
            out[offset + i] = Float.fromBits(LittleEndian.int(bytes, p))
            p += 4
        }
    }

    fun doubles(bytes: ByteArray, position: Int, count: Int, out: DoubleArray, offset: Int) {
        require(position + count.toLong() * 8 <= bytes.size) { "Truncated Parquet page" }
        plainDoubles(bytes, position, count, out, offset)
    }

    /** As [doubles], byte by byte (the platforms without a faster way). */
    fun doublesBytewise(bytes: ByteArray, position: Int, count: Int, out: DoubleArray, offset: Int) {
        var p = position
        for (i in 0 until count) {
            out[offset + i] = Double.fromBits(LittleEndian.long(bytes, p))
            p += 8
        }
    }

    fun booleans(bytes: ByteArray, position: Int, count: Int, out: BooleanArray, offset: Int) {
        require(position + (count + 7) / 8 <= bytes.size) { "Truncated Parquet page" }
        for (i in 0 until count) out[offset + i] = (bytes[position + (i ushr 3)].toInt() ushr (i and 7)) and 1 != 0
    }
}

/**
 * BYTE_STREAM_SPLIT: the k-th bytes of all the values, then the (k+1)-th, ...
 *
 * @author Luc Girardin
 */
internal object ByteStreamSplit {
    fun decode(bytes: ByteArray, position: Int, end: Int, count: Int, width: Int): ByteArray {
        val streams = (end - position) / width
        require(streams >= count) { "Truncated BYTE_STREAM_SPLIT data" }
        val out = ByteArray(count * width)
        for (k in 0 until width) {
            val stream = position + k * streams
            for (i in 0 until count) out[i * width + k] = bytes[stream + i]
        }
        return out
    }

    fun encode(values: ByteArray, count: Int, width: Int, out: ByteBuilder) {
        for (k in 0 until width) for (i in 0 until count) out.byte(values[i * width + k].toInt())
    }
}
