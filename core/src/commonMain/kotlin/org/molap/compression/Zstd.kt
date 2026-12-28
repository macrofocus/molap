/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * Written after Zstandard, Copyright (c) Meta Platforms, Inc. and affiliates (BSD licence):
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.compression

/**
 * Zstandard (RFC 8878) in common code, both ways: the applications read the ZSTD-compressed pages of the Parquet files
 * written by other tools (Polars, DuckDB, pyarrow) and write their own on every platform ([ZstdEncoder]).
 *
 * The whole output is decoded into one array, which also serves as the window of the matches: there is no streaming
 * and no dictionary. The content checksums are skipped, not verified.
 */
object Zstd {
    /** The default level, that of the zstd library and command line. */
    const val DEFAULT_LEVEL = 3

    /**
     * Compresses bytes[offset, offset + length) into one zstd frame at [level] 1 (fastest) .. 22 (smallest), 3 by
     * default; 0 is the default level too, levels below 1 are taken as 1 and above 22 as 22.
     */
    fun compress(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, level: Int = DEFAULT_LEVEL): ByteArray =
        ZstdEncoder.compress(bytes, offset, length, if (level == 0) DEFAULT_LEVEL else level.coerceIn(1, ZstdEncoder.MAX_LEVEL))

    /** Whether [bytes] start with the zstd frame magic number (0xFD2FB528, little-endian). */
    fun isZstd(bytes: ByteArray, offset: Int = 0): Boolean =
        offset >= 0 && offset <= bytes.size - 4 &&
            bytes[offset] == 0x28.toByte() && bytes[offset + 1] == 0xB5.toByte() &&
            bytes[offset + 2] == 0x2F.toByte() && bytes[offset + 3] == 0xFD.toByte()

    /**
     * Decompresses the zstd frames (one or more, concatenated, skippable frames skipped) in bytes[offset, offset + length).
     * [size] is the expected decompressed size when known (Parquet knows it), used to allocate the output once; 0 if unknown.
     * Throws IllegalArgumentException on corrupt input (never loops forever, never reads out of bounds silently).
     */
    fun decompress(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, size: Int = 0): ByteArray {
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length) { "Invalid range" }
        require(size >= 0) { "Invalid size" }
        try {
            return ZstdDecoder(bytes, offset, offset + length, size).decompress()
        } catch (e: IndexOutOfBoundsException) {
            // The bounds are checked where the input is read: this is only a safety net
            throw IllegalArgumentException("Corrupt zstd data", e)
        }
    }
}

/** The constants of the format shared by the decoder and the encoder. */
internal object ZstdFormat {
    const val MAGIC = 0xFD2FB528.toInt()
    const val MAX_BLOCK_SIZE = 1 shl 17
    const val MAX_HUFFMAN_BITS = 11
    const val MAX_WEIGHT_LOG = 6

    /** The largest code and table log of the literal lengths, offsets and match lengths. */
    val MAX_SYMBOLS = intArrayOf(35, 31, 52)
    val MAX_LOGS = intArrayOf(9, 8, 9)

    val LL_BASE = intArrayOf(
        0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 18, 20, 22, 24, 28, 32, 40, 48, 64, 128, 256, 512,
        1024, 2048, 4096, 8192, 16384, 32768, 65536,
    )
    val LL_BITS = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 3, 3, 4, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16)
    val ML_BASE = intArrayOf(
        3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32,
        33, 34, 35, 37, 39, 41, 43, 47, 51, 59, 67, 83, 99, 131, 259, 515, 1027, 2051, 4099, 8195, 16387, 32771, 65539,
    )
    val ML_BITS = intArrayOf(
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2,
        3, 3, 4, 4, 5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16,
    )

    /**
     * The predefined distributions of the literal lengths, offsets and match lengths (RFC 8878 3.1.1.3.2.2), -1 for
     * "less than 1", and their table logs.
     */
    val DEFAULT_DISTRIBUTIONS = arrayOf(
        intArrayOf(
            4, 3, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1, 1,
            2, 2, 2, 2, 2, 2, 2, 2, 2, 3, 2, 1, 1, 1, 1, 1,
            -1, -1, -1, -1,
        ),
        intArrayOf(
            1, 1, 1, 1, 1, 1, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1,
            1, 1, 1, 1, 1, 1, 1, 1, -1, -1, -1, -1, -1,
        ),
        intArrayOf(
            1, 4, 3, 2, 2, 2, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1,
            1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
            1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, -1, -1,
            -1, -1, -1, -1, -1,
        ),
    )
    val DEFAULT_LOGS = intArrayOf(6, 5, 6)
}

/** An FSE decoding table: for each state, (baseline shl 16) or (number of bits shl 8) or symbol. */
private class FseTable(maxLog: Int) {
    val entries = IntArray(1 shl maxLog)
    var log = 0

    /**
     * Builds the table of the distribution of [symbols] symbols whose [counts] (-1 for "less than 1") add up to
     * 1 shl [log] (RFC 8878 4.1.1). [counts] is used as scratch.
     */
    fun build(counts: IntArray, symbols: Int, log: Int) {
        this.log = log
        val size = 1 shl log
        val mask = size - 1
        // The symbols of probability "less than 1" take one cell each at the end of the table
        var high = mask
        for (s in 0 until symbols) if (counts[s] == -1) entries[high--] = s
        // The others are spread over the remaining cells
        val step = (size ushr 1) + (size ushr 3) + 3
        var position = 0
        for (s in 0 until symbols) {
            for (i in 0 until counts[s]) {
                entries[position] = s
                do position = (position + step) and mask while (position > high)
            }
        }
        require(position == 0) { "Invalid FSE table" }
        // The state after each cell: a baseline, plus the next bits of the stream
        for (s in 0 until symbols) if (counts[s] == -1) counts[s] = 1
        for (state in 0 until size) {
            val s = entries[state]
            val next = counts[s]++
            val bits = log - highBit(next)
            entries[state] = (((next shl bits) - size) shl 16) or (bits shl 8) or s
        }
    }

    /** Sets the table of a single symbol, which takes no bits (the RLE mode). */
    fun single(symbol: Int) {
        log = 0
        entries[0] = symbol
    }
}

private fun highBit(x: Int): Int = 31 - x.countLeadingZeroBits()

/**
 * The 4 bytes at [p] of [input], little-endian, those outside [begin, end) being zeros: the bit readers may look a
 * little before or after their stream, the bits they use being checked at the end of the stream.
 */
private fun int32At(input: ByteArray, begin: Int, end: Int, p: Int): Int {
    if (p >= begin && p <= end - 4) {
        return (input[p].toInt() and 0xFF) or ((input[p + 1].toInt() and 0xFF) shl 8) or
            ((input[p + 2].toInt() and 0xFF) shl 16) or (input[p + 3].toInt() shl 24)
    }
    var v = 0
    for (i in 0..3) if (p + i >= begin && p + i < end) v = v or ((input[p + i].toInt() and 0xFF) shl (8 * i))
    return v
}

/**
 * Reads the backward bitstream in [start, streamEnd) of [input] (RFC 8878 4.1): from its end, the bits before the
 * highest 1 of its last byte, towards its start. The bits come from a word of 4 bytes, reloaded when exhausted.
 */
private class BackwardBits(private val input: ByteArray, private val begin: Int, private val end: Int, private val start: Int, streamEnd: Int) {
    /** The number of bits left: 0 at the end of a well-formed stream, negative when reading past its start. */
    var position: Int
    private var word = 0

    /** The bit position of the lowest bit of [word]. */
    private var wordStart: Int

    init {
        require(start < streamEnd) { "Empty bitstream" }
        val last = input[streamEnd - 1].toInt() and 0xFF
        require(last != 0) { "Corrupt bitstream" }
        position = (streamEnd - 1 - start) * 8 + highBit(last)
        wordStart = position
    }

    /** Reads [n] bits, at most 25. */
    fun read(n: Int): Int {
        val p = position - n
        if (p < wordStart) {
            // The word ending at most 7 bits after the position, so that it holds at least 25 bits
            wordStart = (position - 25) and -8
            word = int32At(input, begin, end, start + (wordStart shr 3))
        }
        position = p
        return (word ushr (p - wordStart)) and ((1 shl n) - 1)
    }
}

/**
 * Decodes the frames in [begin, end) of [input] into one array, of [size] bytes when known: the frames (RFC 8878 3.1.1),
 * their blocks, and in the compressed blocks a literals section (raw, RLE or Huffman-coded) and a sequences section
 * (FSE-coded literal lengths, offsets and match lengths), whose sequences copy the literals and the matches.
 */
private class ZstdDecoder(private val input: ByteArray, private val begin: Int, private val end: Int, size: Int) {
    private var out = ByteArray(size)
    private var outSize = 0
    private val sizeKnown = size > 0

    /** Where the current frame starts in [out]: its matches cannot reach before. */
    private var frameStart = 0

    // The repeat offsets
    private var rep0 = 1
    private var rep1 = 4
    private var rep2 = 8

    /** The Huffman table of the literals (the symbol shl 4 or the number of bits), indexed by the next [huffmanBits] bits. */
    private val huffmanTable = IntArray(1 shl MAX_HUFFMAN_BITS)

    /** 0 until the frame has a Huffman table, for the treeless literals. */
    private var huffmanBits = 0
    private val weights = IntArray(256)
    private val weightTable = FseTable(MAX_WEIGHT_LOG)

    /** The literals of the current block: [literalCount] bytes of [literals] from [literalStart] (in the input when raw). */
    private var literals = input
    private var literalStart = 0
    private var literalCount = 0
    private var literalBuffer = ByteArray(0)

    /** The decoding tables of the literal lengths, offsets and match lengths in use, kept for the repeat mode. */
    private val tables = arrayOfNulls<FseTable>(3)
    private val fseTables = arrayOf(FseTable(MAX_LOGS[0]), FseTable(MAX_LOGS[1]), FseTable(MAX_LOGS[2]))
    private val rleTables = arrayOf(FseTable(0), FseTable(0), FseTable(0))
    private val counts = IntArray(64)

    fun decompress(): ByteArray {
        require(begin < end) { "No zstd data" }
        var p = begin
        while (p < end) {
            require(p <= end - 4) { "Truncated zstd data" }
            val magic = int32At(p)
            p = if (magic == MAGIC) {
                frame(p + 4)
            } else if (magic and -16 == SKIPPABLE_MAGIC) {
                require(p <= end - 8) { "Truncated skippable frame" }
                val n = int32At(p + 4)
                require(n >= 0 && n <= end - p - 8) { "Truncated skippable frame" }
                p + 8 + n
            } else {
                throw IllegalArgumentException("Not zstd data")
            }
        }
        return if (outSize == out.size) out else out.copyOf(outSize)
    }

    private fun byte(p: Int): Int = input[p].toInt() and 0xFF

    private fun int32At(p: Int): Int = int32At(input, begin, end, p)

    private fun backwardBits(start: Int, streamEnd: Int) = BackwardBits(input, begin, end, start, streamEnd)

    private fun ensureCapacity(extra: Int) {
        require(extra <= Int.MAX_VALUE - 8 - outSize) { "Too large" }
        if (outSize + extra > out.size) out = out.copyOf(maxOf(minOf(out.size.toLong() * 2, Int.MAX_VALUE - 8L).toInt(), outSize + extra))
    }

    /** Decodes the frame whose header starts at [start] (after the magic number); returns the position after it. */
    private fun frame(start: Int): Int {
        var p = start
        require(p < end) { "Truncated frame header" }
        val descriptor = byte(p++)
        require(descriptor and 0x08 == 0) { "Reserved bit set in the frame header" }
        val singleSegment = descriptor and 0x20 != 0
        val dictionarySize = intArrayOf(0, 1, 2, 4)[descriptor and 3]
        val contentSizeSize = when (descriptor ushr 6) {
            0 -> if (singleSegment) 1 else 0
            1 -> 2
            2 -> 4
            else -> 8
        }
        require((if (singleSegment) 0 else 1) + dictionarySize + contentSizeSize <= end - p) { "Truncated frame header" }
        // The window descriptor: no need for the window size, the whole output being kept
        if (!singleSegment) p++
        for (i in 0 until dictionarySize) require(input[p + i] == 0.toByte()) { "Zstd dictionaries are not supported" }
        p += dictionarySize
        var contentSize = -1L
        if (contentSizeSize > 0) {
            contentSize = 0L
            for (i in 0 until contentSizeSize) contentSize = contentSize or (byte(p + i).toLong() shl (8 * i))
            if (contentSizeSize == 2) contentSize += 256
            p += contentSizeSize
            require(contentSize in 0..Int.MAX_VALUE - 8L - outSize) { "Too large" }
            // Allocates the output once when its size was not given, unless the size is impossible for the input left
            if (!sizeKnown && contentSize <= (end - p).toLong() * MAX_RATIO) ensureCapacity(contentSize.toInt())
        }

        frameStart = outSize
        rep0 = 1
        rep1 = 4
        rep2 = 8
        huffmanBits = 0
        tables.fill(null)
        do {
            require(p <= end - 3) { "Truncated block" }
            val header = byte(p) or (byte(p + 1) shl 8) or (byte(p + 2) shl 16)
            p += 3
            val blockSize = header ushr 3
            require(blockSize <= MAX_BLOCK_SIZE) { "Block too large" }
            when ((header ushr 1) and 3) {
                RAW -> {
                    require(blockSize <= end - p) { "Truncated block" }
                    ensureCapacity(blockSize)
                    input.copyInto(out, outSize, p, p + blockSize)
                    outSize += blockSize
                    p += blockSize
                }
                RLE -> {
                    require(p < end) { "Truncated block" }
                    ensureCapacity(blockSize)
                    out.fill(input[p], outSize, outSize + blockSize)
                    outSize += blockSize
                    p++
                }
                COMPRESSED -> {
                    require(blockSize <= end - p) { "Truncated block" }
                    sequences(literals(p, p + blockSize), p + blockSize)
                    p += blockSize
                }
                else -> throw IllegalArgumentException("Reserved block type")
            }
        } while (header and 1 == 0)
        if (descriptor and 0x04 != 0) {
            // The content checksum (the lowest 32 bits of the XXH64 of the content), not verified
            require(p <= end - 4) { "Truncated checksum" }
            p += 4
        }
        require(contentSize < 0 || contentSize == (outSize - frameStart).toLong()) { "Wrong frame content size" }
        return p
    }

    /** Reads the literals section of the compressed block at [start]; returns the position after it. */
    private fun literals(start: Int, blockEnd: Int): Int {
        require(start < blockEnd) { "Truncated literals" }
        val b0 = byte(start)
        val type = b0 and 3
        val sizeFormat = (b0 ushr 2) and 3
        if (type == RAW || type == RLE) {
            val headerSize = if (sizeFormat and 1 == 0) 1 else if (sizeFormat == 1) 2 else 3
            require(headerSize < blockEnd - start) { "Truncated literals" }
            val n = when (headerSize) {
                1 -> b0 ushr 3
                2 -> (b0 ushr 4) + (byte(start + 1) shl 4)
                else -> (b0 ushr 4) + (byte(start + 1) shl 4) + (byte(start + 2) shl 12)
            }
            require(n <= MAX_BLOCK_SIZE) { "Too many literals" }
            val p = start + headerSize
            literalCount = n
            if (type == RAW) {
                require(n <= blockEnd - p) { "Truncated literals" }
                literals = input
                literalStart = p
                return p + n
            }
            literalBuffer(n).fill(input[p], 0, n)
            return p + 1
        }

        // Huffman-compressed literals, in 1 or 4 streams, with a new Huffman table or that of the previous block
        val headerSize = if (sizeFormat < 2) 3 else sizeFormat + 2
        require(headerSize <= blockEnd - start) { "Truncated literals" }
        val b1 = byte(start + 1)
        val b2 = byte(start + 2)
        val n: Int
        val compressedSize: Int
        when (headerSize) {
            3 -> {
                n = (b0 ushr 4) or ((b1 and 0x3F) shl 4)
                compressedSize = (b1 ushr 6) or (b2 shl 2)
            }
            4 -> {
                val b3 = byte(start + 3)
                n = (b0 ushr 4) or (b1 shl 4) or ((b2 and 0x03) shl 12)
                compressedSize = (b2 ushr 2) or (b3 shl 6)
            }
            else -> {
                val b3 = byte(start + 3)
                val b4 = byte(start + 4)
                n = (b0 ushr 4) or (b1 shl 4) or ((b2 and 0x3F) shl 12)
                compressedSize = (b2 ushr 6) or (b3 shl 2) or (b4 shl 10)
            }
        }
        require(n <= MAX_BLOCK_SIZE) { "Too many literals" }
        var p = start + headerSize
        require(compressedSize <= blockEnd - p) { "Truncated literals" }
        val sectionEnd = p + compressedSize
        if (type == COMPRESSED) {
            p = huffmanTree(p, sectionEnd)
        } else {
            require(huffmanBits > 0) { "Treeless literals without a previous Huffman table" }
        }
        val buffer = literalBuffer(n)
        literalCount = n
        if (sizeFormat == 0) {
            require(huffmanDecode(buffer, p, huffmanStart(p, sectionEnd), 0, n) == 0) { "Corrupt literals" }
        } else {
            // A jump table with the sizes of the first 3 streams, each of (n + 3) / 4 literals
            require(p <= sectionEnd - 6) { "Truncated literals" }
            val end1 = p + 6 + (byte(p) or (byte(p + 1) shl 8))
            val end2 = end1 + (byte(p + 2) or (byte(p + 3) shl 8))
            val end3 = end2 + (byte(p + 4) or (byte(p + 5) shl 8))
            require(end3 <= sectionEnd) { "Corrupt literals" }
            val segment = (n + 3) / 4
            require(3 * segment <= n) { "Corrupt literals" }
            val start1 = p + 6
            var p1 = huffmanStart(start1, end1)
            var p2 = huffmanStart(end1, end2)
            var p3 = huffmanStart(end2, end3)
            var p4 = huffmanStart(end3, sectionEnd)
            // The 4 streams interleaved, which lets the processor decode them in parallel, as long as the 4th lasts
            val count4 = n - 3 * segment
            var o = 0
            while (o < count4 - 1) {
                p1 = huffmanDecode2(buffer, start1, p1, o)
                p2 = huffmanDecode2(buffer, end1, p2, segment + o)
                p3 = huffmanDecode2(buffer, end2, p3, 2 * segment + o)
                p4 = huffmanDecode2(buffer, end3, p4, 3 * segment + o)
                o += 2
            }
            p1 = huffmanDecode(buffer, start1, p1, o, segment - o)
            p2 = huffmanDecode(buffer, end1, p2, segment + o, segment - o)
            p3 = huffmanDecode(buffer, end2, p3, 2 * segment + o, segment - o)
            p4 = huffmanDecode(buffer, end3, p4, 3 * segment + o, count4 - o)
            require(p1 == 0 && p2 == 0 && p3 == 0 && p4 == 0) { "Corrupt literals" }
        }
        return sectionEnd
    }

    private fun literalBuffer(n: Int): ByteArray {
        if (literalBuffer.size < n) literalBuffer = ByteArray(maxOf(n, minOf(MAX_BLOCK_SIZE, 2 * literalBuffer.size)))
        literals = literalBuffer
        literalStart = 0
        return literalBuffer
    }

    /** Reads the Huffman tree description at [start] into [huffmanTable]; returns the position after it. */
    private fun huffmanTree(start: Int, sectionEnd: Int): Int {
        require(start < sectionEnd) { "Truncated Huffman tree" }
        val header = byte(start)
        val count: Int
        val next: Int
        if (header >= 128) {
            // The weights directly, 4 bits each
            count = header - 127
            next = start + 1 + (count + 1) / 2
            require(next <= sectionEnd) { "Truncated Huffman tree" }
            for (i in 0 until count) {
                val b = byte(start + 1 + (i shr 1))
                weights[i] = if (i and 1 == 0) b ushr 4 else b and 15
            }
        } else {
            // The weights compressed with FSE, decoded with two interleaved states
            next = start + 1 + header
            require(header > 0 && next <= sectionEnd) { "Truncated Huffman tree" }
            val p = fseTable(start + 1, next, MAX_HUFFMAN_BITS, MAX_WEIGHT_LOG, weightTable)
            val entries = weightTable.entries
            val bits = backwardBits(p, next)
            var state1 = bits.read(weightTable.log)
            var state2 = bits.read(weightTable.log)
            var n = 0
            // Until the stream is exhausted, the last weight being that of the other state
            while (true) {
                require(n <= 252) { "Corrupt Huffman tree" }
                var e = entries[state1]
                weights[n++] = e and 0xFF
                state1 = (e ushr 16) + bits.read((e ushr 8) and 0xFF)
                if (bits.position < 0) {
                    weights[n++] = entries[state2] and 0xFF
                    break
                }
                e = entries[state2]
                weights[n++] = e and 0xFF
                state2 = (e ushr 16) + bits.read((e ushr 8) and 0xFF)
                if (bits.position < 0) {
                    weights[n++] = entries[state1] and 0xFF
                    break
                }
            }
            count = n
        }

        // The weight of the last symbol makes the sum of the 2^(weight - 1) a power of 2
        var total = 0
        for (i in 0 until count) {
            val w = weights[i]
            require(w <= MAX_HUFFMAN_BITS) { "Corrupt Huffman tree" }
            if (w > 0) total += 1 shl (w - 1)
        }
        require(total > 0) { "Corrupt Huffman tree" }
        val maxBits = highBit(total) + 1
        require(maxBits <= MAX_HUFFMAN_BITS) { "Corrupt Huffman tree" }
        val rest = (1 shl maxBits) - total
        require(rest and (rest - 1) == 0) { "Corrupt Huffman tree" }
        weights[count] = highBit(rest) + 1
        val symbols = count + 1

        // The table, from the lowest weights (the longest codes) upwards, each symbol filling 2^(weight - 1) cells
        val rankStart = IntArray(MAX_HUFFMAN_BITS + 1)
        for (s in 0 until symbols) rankStart[weights[s]]++
        var position = 0
        for (w in 1..MAX_HUFFMAN_BITS) {
            val n = rankStart[w]
            rankStart[w] = position
            position += n shl (w - 1)
        }
        for (s in 0 until symbols) {
            val w = weights[s]
            if (w == 0) continue
            val from = rankStart[w]
            val to = from + (1 shl (w - 1))
            huffmanTable.fill((s shl 4) or (maxBits + 1 - w), from, to)
            rankStart[w] = to
        }
        huffmanBits = maxBits
        return next
    }

    /** The bit position of the end of the Huffman stream ending at [streamEnd]: before the highest 1 of its last byte. */
    private fun huffmanStart(start: Int, streamEnd: Int): Int {
        require(start < streamEnd) { "Empty Huffman stream" }
        val last = byte(streamEnd - 1)
        require(last != 0) { "Corrupt Huffman stream" }
        return (streamEnd - 1 - start) * 8 + highBit(last)
    }

    /**
     * Decodes [count] literals into [buffer] from [to], from the Huffman stream starting at [start] whose bits before
     * [position] are left; returns the position after them.
     */
    private fun huffmanDecode(buffer: ByteArray, start: Int, position: Int, to: Int, count: Int): Int {
        var p = position
        var o = to
        val last = to + count
        while (o < last - 1) {
            p = huffmanDecode2(buffer, start, p, o)
            o += 2
        }
        if (o < last) {
            val bits = huffmanBits
            val q = p - bits
            val e = huffmanTable[(int32At(start + (q shr 3)) ushr (q and 7)) and ((1 shl bits) - 1)]
            buffer[o] = (e ushr 4).toByte()
            p -= e and 15
        }
        return p
    }

    /** Decodes 2 literals at once (4 bytes hold at least 25 bits); returns the position after them. */
    private fun huffmanDecode2(buffer: ByteArray, start: Int, position: Int, o: Int): Int {
        val table = huffmanTable
        val bits = huffmanBits
        val mask = (1 shl bits) - 1
        val q = position - 2 * bits
        val v = int32At(start + (q shr 3)) ushr (q and 7)
        val e1 = table[(v ushr bits) and mask]
        val n1 = e1 and 15
        val e2 = table[(v ushr (bits - n1)) and mask]
        buffer[o] = (e1 ushr 4).toByte()
        buffer[o + 1] = (e2 ushr 4).toByte()
        return position - n1 - (e2 and 15)
    }

    /**
     * Reads the FSE table description at [start] (RFC 8878 4.1.1) and builds [table] from it; returns the position
     * after it.
     */
    private fun fseTable(start: Int, sectionEnd: Int, maxSymbol: Int, maxLog: Int, table: FseTable): Int {
        require(start < sectionEnd) { "Truncated FSE table" }
        val counts = counts
        val log = (byte(start) and 15) + 5
        require(log <= maxLog) { "Corrupt FSE table" }
        var position = 4
        var remaining = (1 shl log) + 1
        var threshold = 1 shl log
        var nbBits = log + 1
        var symbols = 0
        while (true) {
            // A value of nbBits - 1 or nbBits bits, the small values taking one bit less
            val v = int32At(start + (position ushr 3)) ushr (position and 7)
            val max = 2 * threshold - 1 - remaining
            var count: Int
            if (v and (threshold - 1) < max) {
                count = v and (threshold - 1)
                position += nbBits - 1
            } else {
                count = v and (2 * threshold - 1)
                if (count >= threshold) count -= max
                position += nbBits
            }
            count--
            remaining -= if (count < 0) 1 else count
            counts[symbols++] = count
            if (count == 0) {
                // Runs of zero probabilities, by 2 bits, 3 meaning that more follow
                while (true) {
                    val r = (int32At(start + (position ushr 3)) ushr (position and 7)) and 3
                    position += 2
                    require(symbols + r <= maxSymbol + 1) { "Corrupt FSE table" }
                    for (i in 0 until r) counts[symbols++] = 0
                    if (r != 3) break
                }
            }
            if (remaining < threshold) {
                if (remaining <= 1) break
                nbBits = highBit(remaining) + 1
                threshold = 1 shl (nbBits - 1)
            }
            require(symbols <= maxSymbol) { "Corrupt FSE table" }
        }
        require(remaining == 1 && symbols <= maxSymbol + 1) { "Corrupt FSE table" }
        val next = start + ((position + 7) ushr 3)
        require(next <= sectionEnd) { "Truncated FSE table" }
        table.build(counts, symbols, log)
        return next
    }

    /** Reads the sequences section of the compressed block at [start] and executes its sequences. */
    private fun sequences(start: Int, blockEnd: Int) {
        var p = start
        require(p < blockEnd) { "Truncated sequences" }
        var count = byte(p++)
        if (count >= 128) {
            if (count == 255) {
                require(p <= blockEnd - 2) { "Truncated sequences" }
                count = byte(p) + (byte(p + 1) shl 8) + 0x7F00
                p += 2
            } else {
                require(p < blockEnd) { "Truncated sequences" }
                count = ((count - 128) shl 8) + byte(p++)
            }
        }
        if (count == 0) {
            require(p == blockEnd) { "Extra data in the sequences section" }
            outSize = copyLiterals(outSize, literalStart, literalCount)
            return
        }
        require(p < blockEnd) { "Truncated sequences" }
        val modes = byte(p++)
        require(modes and 3 == 0) { "Reserved bits set in the sequences section" }
        p = sequenceTable(LL, modes ushr 6, p, blockEnd)
        p = sequenceTable(OF, (modes ushr 4) and 3, p, blockEnd)
        p = sequenceTable(ML, (modes ushr 2) and 3, p, blockEnd)
        execute(p, blockEnd, count)
    }

    /** Sets the decoding table of a [kind] of codes from its [mode]; returns the position after its description. */
    private fun sequenceTable(kind: Int, mode: Int, start: Int, blockEnd: Int): Int {
        var p = start
        tables[kind] = when (mode) {
            PREDEFINED -> PREDEFINED_TABLES[kind]
            RLE -> {
                require(p < blockEnd) { "Truncated sequences" }
                val symbol = byte(p++)
                require(symbol <= MAX_SYMBOLS[kind]) { "Corrupt sequences" }
                rleTables[kind].also { it.single(symbol) }
            }
            COMPRESSED -> {
                val table = fseTables[kind]
                p = fseTable(p, blockEnd, MAX_SYMBOLS[kind], MAX_LOGS[kind], table)
                table
            }
            else -> tables[kind] ?: throw IllegalArgumentException("No previous table to repeat")
        }
        return p
    }

    /**
     * Decodes the [count] sequences of the bitstream in [start, blockEnd) and executes them: each copies literals,
     * then a match from the output.
     */
    private fun execute(start: Int, blockEnd: Int, count: Int) {
        val bits = backwardBits(start, blockEnd)
        val llTable = tables[LL]!!
        val ofTable = tables[OF]!!
        val mlTable = tables[ML]!!
        val llEntries = llTable.entries
        val ofEntries = ofTable.entries
        val mlEntries = mlTable.entries
        var llState = bits.read(llTable.log)
        var ofState = bits.read(ofTable.log)
        var mlState = bits.read(mlTable.log)

        var r0 = rep0
        var r1 = rep1
        var r2 = rep2
        val lits = literals
        var lit = literalStart
        val litEnd = literalStart + literalCount
        var op = outSize
        val blockLimit = op + MAX_BLOCK_SIZE
        var o = out
        var room = minOf(o.size, blockLimit)
        for (i in 1..count) {
            val ll = llEntries[llState]
            val ml = mlEntries[mlState]
            val of = ofEntries[ofState]

            // The extra bits: offset, match length, literal length
            val ofCode = of and 0xFF
            val offset = if (ofCode <= 25) {
                (1 shl ofCode) + bits.read(ofCode)
            } else {
                require(ofCode <= 30) { "Offset too large" }
                (1 shl ofCode) + (bits.read(ofCode - 16) shl 16) + bits.read(16)
            }
            val mlCode = ml and 0xFF
            val matchLength = ML_BASE[mlCode] + bits.read(ML_BITS[mlCode])
            val llCode = ll and 0xFF
            val literalLength = LL_BASE[llCode] + bits.read(LL_BITS[llCode])

            // The next states, but after the last sequence
            if (i != count) {
                llState = (ll ushr 16) + bits.read((ll ushr 8) and 0xFF)
                mlState = (ml ushr 16) + bits.read((ml ushr 8) and 0xFF)
                ofState = (of ushr 16) + bits.read((of ushr 8) and 0xFF)
            }

            // A new offset, or one of the 3 repeat offsets (shifted by one when there are no literals)
            if (offset > 3) {
                r2 = r1
                r1 = r0
                r0 = offset - 3
            } else {
                val index = if (literalLength == 0) offset else offset - 1
                if (index != 0) {
                    val repeat = when (index) {
                        1 -> r1
                        2 -> r2
                        else -> r0 - 1
                    }
                    if (index != 1) r2 = r1
                    r1 = r0
                    r0 = repeat
                }
            }

            require(literalLength <= litEnd - lit) { "Corrupt sequences" }
            val length = literalLength + matchLength
            if (length > room - op) {
                require(length <= blockLimit - op) { "Block too large" }
                outSize = op
                ensureCapacity(length)
                o = out
                room = minOf(o.size, blockLimit)
            }
            // The literals
            if (literalLength > 0) {
                lits.copyInto(o, op, lit, lit + literalLength)
                op += literalLength
                lit += literalLength
            }
            // The match
            val distance = r0
            require(distance in 1..op - frameStart) { "Corrupt offset" }
            val from = op - distance
            if (distance >= matchLength) {
                o.copyInto(o, op, from, from + matchLength)
            } else if (matchLength < 16) {
                for (k in 0 until matchLength) o[op + k] = o[from + k]
            } else {
                // Overlapping: the period of the match repeated, by copies of what is already there
                var to = op
                val matchEnd = op + matchLength
                while (to < matchEnd) {
                    val n = minOf(matchEnd - to, to - from)
                    o.copyInto(o, to, from, from + n)
                    to += n
                }
            }
            op += matchLength
        }
        require(bits.position == 0) { "Corrupt sequences" }
        rep0 = r0
        rep1 = r1
        rep2 = r2
        outSize = copyLiterals(op, lit, litEnd - lit)
    }

    /** Copies the [n] literals from [from] at [op] of the output; returns the new end of the output. */
    private fun copyLiterals(op: Int, from: Int, n: Int): Int {
        outSize = op
        ensureCapacity(n)
        literals.copyInto(out, op, from, from + n)
        return op + n
    }

    private companion object {
        const val MAGIC = ZstdFormat.MAGIC
        const val SKIPPABLE_MAGIC = 0x184D2A50
        const val MAX_BLOCK_SIZE = ZstdFormat.MAX_BLOCK_SIZE
        /** The largest decompressed size of an input byte (in an RLE block), to reject the corrupt content sizes. */
        const val MAX_RATIO = 1 shl 15
        const val MAX_HUFFMAN_BITS = ZstdFormat.MAX_HUFFMAN_BITS
        const val MAX_WEIGHT_LOG = ZstdFormat.MAX_WEIGHT_LOG

        // The block types, the literals block types and the sequence table modes share their numbers
        const val RAW = 0
        const val RLE = 1
        const val COMPRESSED = 2
        const val PREDEFINED = 0

        // The kinds of sequence codes
        const val LL = 0
        const val OF = 1
        const val ML = 2
        val MAX_SYMBOLS = ZstdFormat.MAX_SYMBOLS
        val MAX_LOGS = ZstdFormat.MAX_LOGS

        val LL_BASE = ZstdFormat.LL_BASE
        val LL_BITS = ZstdFormat.LL_BITS
        val ML_BASE = ZstdFormat.ML_BASE
        val ML_BITS = ZstdFormat.ML_BITS

        /** The predefined distributions of the literal lengths, offsets and match lengths (RFC 8878 3.1.1.3.2.2). */
        val PREDEFINED_TABLES = Array(3) { predefined(ZstdFormat.DEFAULT_LOGS[it], ZstdFormat.DEFAULT_DISTRIBUTIONS[it]) }

        fun predefined(log: Int, counts: IntArray): FseTable =
            FseTable(log).also { it.build(counts.copyOf(), counts.size, log) }
    }
}
