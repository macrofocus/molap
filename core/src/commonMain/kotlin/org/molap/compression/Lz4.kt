/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

/**
 * Decompresses LZ4 in common code, as Parquet files use it: the raw block format of the LZ4_RAW codec, and for the
 * deprecated LZ4 codec, whatever its writer produced: the framing of Hadoop (parquet-java: blocks after their sizes,
 * big-endian), the LZ4 frame format (with its magic number), or a raw block.
 *
 * @author Luc Girardin
 */
object Lz4 {
    private const val FRAME_MAGIC = 0x184D2204
    private const val SKIPPABLE_MAGIC_MASK = 0x184D2A50.toInt() ushr 4

    /** Whether [bytes] start with the magic number of the LZ4 frame format. */
    fun isFrame(bytes: ByteArray, offset: Int = 0): Boolean = offset + 4 <= bytes.size && int(bytes, offset) == FRAME_MAGIC

    /**
     * Decompresses the raw LZ4 block in bytes[offset, offset + length), of [size] bytes once decompressed if known (0
     * otherwise).
     */
    fun decompressBlock(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, size: Int = 0): ByteArray {
        checkRange(bytes, offset, length)
        val out = Output(if (size > 0) size else maxOf(64, length * 3))
        block(bytes, offset, offset + length, out)
        require(size <= 0 || out.size == size) { "LZ4 block of ${out.size} bytes, $size expected" }
        return out.toByteArray()
    }

    /**
     * Decompresses data of the deprecated LZ4 codec of Parquet (and of the LZ4 frames of other tools): an LZ4 frame if
     * it starts with its magic number; the framing of Hadoop if its sizes add up; otherwise a raw block.
     */
    fun decompress(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, size: Int = 0): ByteArray {
        checkRange(bytes, offset, length)
        if (isFrame(bytes, offset)) return decompressFrame(bytes, offset, length, size)
        hadoop(bytes, offset, length, size)?.let { return it }
        return decompressBlock(bytes, offset, length, size)
    }

    /** Decompresses the LZ4 frames (RFC-like LZ4 Frame Format 1.6) in bytes[offset, offset + length). */
    fun decompressFrame(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, size: Int = 0): ByteArray {
        checkRange(bytes, offset, length)
        val end = offset + length
        val out = Output(if (size > 0) size else maxOf(64, length * 3))
        var p = offset
        while (p < end) {
            require(p + 4 <= end) { "Truncated LZ4 frame" }
            val magic = int(bytes, p)
            p += 4
            if (magic ushr 4 == SKIPPABLE_MAGIC_MASK) {
                // A skippable frame: its size, then data to ignore
                require(p + 4 <= end) { "Truncated LZ4 skippable frame" }
                val skip = int(bytes, p).toLong() and 0xffffffffL
                require(p + 4 + skip <= end) { "Truncated LZ4 skippable frame" }
                p += 4 + skip.toInt()
                continue
            }
            require(magic == FRAME_MAGIC) { "Not an LZ4 frame" }
            require(p + 3 <= end) { "Truncated LZ4 frame header" }
            val flags = bytes[p].toInt() and 0xff
            require(flags ushr 6 == 1) { "Unsupported LZ4 frame version" }
            val blockChecksum = flags and 0x10 != 0
            val contentSize = flags and 0x08 != 0
            val contentChecksum = flags and 0x04 != 0
            val dictionary = flags and 0x01 != 0
            p += 2 + (if (contentSize) 8 else 0) + (if (dictionary) 4 else 0) + 1
            require(!dictionary) { "LZ4 frames with a dictionary are not supported" }
            require(p <= end) { "Truncated LZ4 frame header" }
            while (true) {
                require(p + 4 <= end) { "Truncated LZ4 frame" }
                val header = int(bytes, p)
                p += 4
                if (header == 0) break
                val blockSize = header and 0x7fffffff
                require(blockSize <= end - p) { "Truncated LZ4 block" }
                if (header < 0) {
                    // Stored uncompressed
                    out.write(bytes, p, blockSize)
                } else {
                    block(bytes, p, p + blockSize, out)
                }
                p += blockSize + (if (blockChecksum) 4 else 0)
            }
            if (contentChecksum) p += 4
            require(p <= end) { "Truncated LZ4 frame" }
        }
        return out.toByteArray()
    }

    /**
     * The framing of Hadoop's Lz4Codec, which parquet-java writes for the LZ4 codec: blocks of the decompressed size and
     * the compressed size (big-endian), then the raw block. Null if the sizes do not describe [length] bytes exactly.
     */
    private fun hadoop(bytes: ByteArray, offset: Int, length: Int, size: Int): ByteArray? {
        val end = offset + length
        // The sizes must add up before anything is decompressed
        var p = offset
        var total = 0L
        while (p < end) {
            if (p + 8 > end) return null
            val decompressed = bigEndian(bytes, p).toLong() and 0xffffffffL
            val compressed = bigEndian(bytes, p + 4).toLong() and 0xffffffffL
            p += 8
            if (compressed > end - p) return null
            total += decompressed
            p += compressed.toInt()
        }
        if (p != end || (size > 0 && total != size.toLong()) || total > Int.MAX_VALUE) return null
        return try {
            val out = Output(total.toInt())
            p = offset
            while (p < end) {
                val decompressed = bigEndian(bytes, p)
                val compressed = bigEndian(bytes, p + 4)
                p += 8
                val before = out.size
                block(bytes, p, p + compressed, out)
                if (out.size - before != decompressed) return null
                p += compressed
            }
            out.toByteArray()
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Decodes the sequences of a raw block, bytes[from, to), appending to [out] (whose earlier bytes it may copy). */
    private fun block(bytes: ByteArray, from: Int, to: Int, out: Output) {
        var p = from
        while (p < to) {
            val token = bytes[p++].toInt() and 0xff
            // The literals
            var literals = token ushr 4
            if (literals == 15) {
                while (true) {
                    require(p < to) { "Truncated LZ4 literal length" }
                    val b = bytes[p++].toInt() and 0xff
                    literals += b
                    require(literals >= 0) { "Damaged LZ4 literal length" }
                    if (b != 255) break
                }
            }
            require(literals <= to - p) { "Truncated LZ4 literals" }
            out.write(bytes, p, literals)
            p += literals
            // The last sequence has no match
            if (p == to) break
            require(p + 2 <= to) { "Truncated LZ4 match offset" }
            val distance = (bytes[p].toInt() and 0xff) or ((bytes[p + 1].toInt() and 0xff) shl 8)
            p += 2
            var match = token and 15
            if (match == 15) {
                while (true) {
                    require(p < to) { "Truncated LZ4 match length" }
                    val b = bytes[p++].toInt() and 0xff
                    match += b
                    require(match >= 0) { "Damaged LZ4 match length" }
                    if (b != 255) break
                }
            }
            match += 4
            require(distance in 1..out.size) { "LZ4 match distance $distance out of 1..${out.size}" }
            out.copy(distance, match)
        }
    }

    /** A growing output, from which earlier bytes are copied. */
    private class Output(capacity: Int) {
        var buffer = ByteArray(maxOf(16, capacity))
        var size = 0

        private fun ensure(extra: Int) {
            val needed = size.toLong() + extra
            require(needed <= Int.MAX_VALUE - 8) { "LZ4 output too large" }
            if (needed > buffer.size) buffer = buffer.copyOf(maxOf(needed, minOf(Int.MAX_VALUE - 8L, buffer.size * 2L)).toInt())
        }

        fun write(bytes: ByteArray, offset: Int, length: Int) {
            ensure(length)
            bytes.copyInto(buffer, size, offset, offset + length)
            size += length
        }

        fun copy(distance: Int, length: Int) {
            ensure(length)
            val b = buffer
            var from = size - distance
            if (distance >= length) {
                b.copyInto(b, size, from, from + length)
                size += length
            } else {
                // Overlapping: the bytes just copied are copied again
                val end = size + length
                var to = size
                while (to < end) b[to++] = b[from++]
                size = end
            }
        }

        fun toByteArray(): ByteArray = if (size == buffer.size) buffer else buffer.copyOf(size)
    }

    private fun int(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8) or ((bytes[at + 2].toInt() and 0xff) shl 16) or ((bytes[at + 3].toInt() and 0xff) shl 24)

    private fun bigEndian(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xff) shl 24) or ((bytes[at + 1].toInt() and 0xff) shl 16) or ((bytes[at + 2].toInt() and 0xff) shl 8) or (bytes[at + 3].toInt() and 0xff)

    private fun checkRange(bytes: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length) { "Range $offset+$length out of 0..${bytes.size}" }
    }
}
