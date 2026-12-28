/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

/**
 * Thrown when inflating would give more than [limit] bytes: a zip bomb, or data too large to be read whole, rather than
 * running out of memory.
 *
 * @author Luc Girardin
 */
class InflateLimitException(val limit: Long) : IllegalArgumentException("The compressed data inflates to more than $limit bytes")

/**
 * Decompresses DEFLATE data (RFC 1951) and gzip files (RFC 1952) in common code, so that the browser applications
 * read the zips and gzip files of the desktop applications synchronously, as java.util.zip does on the JVM.
 *
 * What is allocated never depends on the sizes the headers declare alone: at most what the compressed data can inflate
 * to ([MAX_RATIO]), and the output stops with an [InflateLimitException] beyond the limit given (by default
 * [DEFAULT_LIMIT]).
 *
 * @author Luc Girardin
 */
object Inflate {
    /** The default limit of the inflated data: 1 GiB. */
    const val DEFAULT_LIMIT: Int = 1 shl 30

    /** The most DEFLATE inflates a byte to: 258 bytes for a length code of 1 bit and a distance code of 1 bit. */
    const val MAX_RATIO: Int = 1032


    /** Whether [bytes] start like a gzip file. */
    fun isGzip(bytes: ByteArray): Boolean = bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()

    /**
     * Inflates the raw DEFLATE data of [length] bytes of [input] from [offset] (as a deflated zip entry).
     *
     * @param size the size of the inflated data when known, as in a zip directory, or 0: allocated up front when the
     *             compressed data can inflate to that much
     * @param limit the most bytes the data may inflate to
     * @throws InflateLimitException when it inflates to more
     */
    fun inflateRaw(input: ByteArray, offset: Int = 0, length: Int = input.size - offset, size: Int = 0, limit: Int = DEFAULT_LIMIT): ByteArray {
        require(offset >= 0 && length >= 0 && length <= input.size - offset) { "Truncated compressed data" }
        val inflater = Inflater(input, offset, offset + length, size, limit)
        inflater.inflate()
        return inflater.output()
    }

    /**
     * Decompresses a gzip file, of one or more members.
     *
     * @param limit the most bytes the members may inflate to together
     * @throws InflateLimitException when they inflate to more
     */
    fun gunzip(bytes: ByteArray, limit: Int = DEFAULT_LIMIT): ByteArray {
        var position = 0
        var result: ByteArray? = null
        while (position + 18 <= bytes.size && bytes[position] == 0x1f.toByte() && bytes[position + 1] == 0x8b.toByte()) {
            require(bytes[position + 2] == 8.toByte()) { "Unsupported gzip compression method" }
            val flags = bytes[position + 3].toInt()
            var p = position + 10
            if (flags and FEXTRA != 0) p += 2 + ((bytes[p].toInt() and 0xFF) or ((bytes[p + 1].toInt() and 0xFF) shl 8))
            if (flags and FNAME != 0) p = skipZeroTerminated(bytes, p)
            if (flags and FCOMMENT != 0) p = skipZeroTerminated(bytes, p)
            if (flags and FHCRC != 0) p += 2
            // The size of the member modulo 2^32, in its trailer
            val inflater = Inflater(bytes, p, bytes.size, 0, limit - (result?.size ?: 0))
            inflater.inflate()
            val member = inflater.output()
            position = inflater.consumed() + 8
            require(position <= bytes.size) { "Truncated gzip file" }
            result = if (result == null) member else result + member
        }
        return result ?: throw IllegalArgumentException("Not a gzip file")
    }

    private fun skipZeroTerminated(bytes: ByteArray, from: Int): Int {
        var p = from
        while (bytes[p] != 0.toByte()) p++
        return p + 1
    }

    private const val FHCRC = 2
    private const val FEXTRA = 4
    private const val FNAME = 8
    private const val FCOMMENT = 16
}

/** A canonical Huffman code as a table indexed by the next [bits] bits of input: the symbol shl 4 or its length. */
private class Huffman(lengths: IntArray, count: Int) {
    val bits: Int
    val table: IntArray

    init {
        val counts = IntArray(MAX_BITS + 1)
        for (i in 0 until count) counts[lengths[i]]++
        counts[0] = 0
        var max = 0
        for (len in 1..MAX_BITS) if (counts[len] != 0) max = len
        bits = maxOf(max, 1)
        table = IntArray(1 shl bits)
        val next = IntArray(MAX_BITS + 2)
        var code = 0
        for (len in 1..MAX_BITS) {
            code = (code + counts[len - 1]) shl 1
            next[len] = code
        }
        for (symbol in 0 until count) {
            val len = lengths[symbol]
            if (len == 0) continue
            val c = next[len]++
            require(c < (1 shl len)) { "Invalid Huffman code" }
            // The codes are read from the least significant bit: index by the reversed code
            var reversed = 0
            for (i in 0 until len) reversed = reversed or (((c ushr i) and 1) shl (len - 1 - i))
            val entry = (symbol shl 4) or len
            var i = reversed
            while (i < table.size) {
                table[i] = entry
                i += 1 shl len
            }
        }
    }

    companion object {
        const val MAX_BITS = 15
    }
}

private class Inflater(private val input: ByteArray, private var position: Int, private val end: Int, size: Int, private val limit: Int) {
    private var bitBuffer = 0
    private var bitCount = 0

    // The declared size when the data can inflate to it (not more than the limit either), a guess otherwise
    private var out = ByteArray(
        (if (size > 0) minOf(size.toLong(), (end - position).toLong() * Inflate.MAX_RATIO + 1024) else maxOf(1024L, (end - position) * 4L))
            .coerceAtMost(limit.toLong()).coerceAtLeast(0).toInt()
    )
    private var outSize = 0

    fun output(): ByteArray = if (outSize == out.size) out else out.copyOf(outSize)

    /** The position after the last byte of the compressed data. */
    fun consumed(): Int = position - (bitCount ushr 3)

    /** Makes [n] bits available (up to 24), with zeros past the end, caught by [checkEnd]. */
    private fun need(n: Int) {
        while (bitCount < n) {
            val b = if (position < end) input[position].toInt() and 0xFF else 0
            position++
            bitBuffer = bitBuffer or (b shl bitCount)
            bitCount += 8
        }
    }

    private fun bits(n: Int): Int {
        if (n == 0) return 0
        need(n)
        val value = bitBuffer and ((1 shl n) - 1)
        bitBuffer = bitBuffer ushr n
        bitCount -= n
        return value
    }

    private fun checkEnd() {
        if (consumed() > end) throw IllegalArgumentException("Truncated compressed data")
    }

    private fun decode(code: Huffman): Int {
        need(code.bits)
        val entry = code.table[bitBuffer and ((1 shl code.bits) - 1)]
        val len = entry and 15
        if (len == 0) throw IllegalArgumentException("Invalid compressed data")
        bitBuffer = bitBuffer ushr len
        bitCount -= len
        return entry ushr 4
    }

    private fun ensureCapacity(extra: Int) {
        val needed = outSize.toLong() + extra
        if (needed > out.size) {
            if (needed > limit) throw InflateLimitException(limit.toLong())
            out = out.copyOf(maxOf(out.size * 2L, needed).coerceAtMost(limit.toLong()).toInt())
        }
    }

    fun inflate() {
        do {
            val last = bits(1)
            when (bits(2)) {
                0 -> stored()
                1 -> codes(FIXED_LITERALS, FIXED_DISTANCES)
                2 -> dynamic()
                else -> throw IllegalArgumentException("Invalid block type")
            }
            checkEnd()
        } while (last == 0)
    }

    private fun stored() {
        // The rest of the current byte is dropped
        bitBuffer = 0
        position -= bitCount ushr 3
        bitCount = 0
        if (position + 4 > end) throw IllegalArgumentException("Truncated compressed data")
        val len = (input[position].toInt() and 0xFF) or ((input[position + 1].toInt() and 0xFF) shl 8)
        val nlen = (input[position + 2].toInt() and 0xFF) or ((input[position + 3].toInt() and 0xFF) shl 8)
        if (len != nlen.inv() and 0xFFFF) throw IllegalArgumentException("Invalid stored block")
        position += 4
        if (position + len > end) throw IllegalArgumentException("Truncated compressed data")
        ensureCapacity(len)
        input.copyInto(out, outSize, position, position + len)
        outSize += len
        position += len
    }

    private fun dynamic() {
        val literalCount = bits(5) + 257
        val distanceCount = bits(5) + 1
        val codeCount = bits(4) + 4
        if (literalCount > 286 || distanceCount > 30) throw IllegalArgumentException("Invalid dynamic block")
        val codeLengths = IntArray(19)
        for (i in 0 until codeCount) codeLengths[ORDER[i]] = bits(3)
        val lengthCode = Huffman(codeLengths, 19)
        val lengths = IntArray(literalCount + distanceCount)
        var i = 0
        while (i < lengths.size) {
            val symbol = decode(lengthCode)
            if (symbol < 16) {
                lengths[i++] = symbol
            } else {
                var repeat: Int
                var value = 0
                when (symbol) {
                    16 -> {
                        if (i == 0) throw IllegalArgumentException("Invalid repeat")
                        value = lengths[i - 1]
                        repeat = 3 + bits(2)
                    }
                    17 -> repeat = 3 + bits(3)
                    else -> repeat = 11 + bits(7)
                }
                if (i + repeat > lengths.size) throw IllegalArgumentException("Invalid repeat")
                while (repeat-- > 0) lengths[i++] = value
            }
        }
        if (lengths[256] == 0) throw IllegalArgumentException("No end of block code")
        codes(Huffman(lengths, literalCount), Huffman(lengths.copyOfRange(literalCount, lengths.size), distanceCount))
    }

    private fun codes(literals: Huffman, distances: Huffman) {
        while (true) {
            val symbol = decode(literals)
            if (symbol < 256) {
                ensureCapacity(1)
                out[outSize++] = symbol.toByte()
            } else if (symbol == 256) {
                return
            } else {
                val s = symbol - 257
                if (s >= 29) throw IllegalArgumentException("Invalid length code")
                val length = LENGTH_BASE[s] + bits(LENGTH_EXTRA[s])
                val d = decode(distances)
                if (d >= 30) throw IllegalArgumentException("Invalid distance code")
                val distance = DISTANCE_BASE[d] + bits(DISTANCE_EXTRA[d])
                if (distance > outSize) throw IllegalArgumentException("Distance too far back")
                ensureCapacity(length)
                var from = outSize - distance
                if (distance >= length) {
                    out.copyInto(out, outSize, from, from + length)
                    outSize += length
                } else {
                    // Overlapping: byte by byte
                    repeat(length) { out[outSize++] = out[from++] }
                }
            }
        }
    }

    private companion object {
        val ORDER = intArrayOf(16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15)
        val LENGTH_BASE = intArrayOf(3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258)
        val LENGTH_EXTRA = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0)
        val DISTANCE_BASE = intArrayOf(
            1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097,
            6145, 8193, 12289, 16385, 24577,
        )
        val DISTANCE_EXTRA = intArrayOf(0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13)
        val FIXED_LITERALS = Huffman(IntArray(288) { if (it < 144) 8 else if (it < 256) 9 else if (it < 280) 7 else 8 }, 288)
        val FIXED_DISTANCES = Huffman(IntArray(30) { 5 }, 30)
    }
}
