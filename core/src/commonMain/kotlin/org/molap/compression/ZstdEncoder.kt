/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * Written after Zstandard, Copyright (c) Meta Platforms, Inc. and affiliates (BSD licence):
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.compression

import org.molap.compression.ZstdFormat.LL_BASE
import org.molap.compression.ZstdFormat.LL_BITS
import org.molap.compression.ZstdFormat.MAX_BLOCK_SIZE
import org.molap.compression.ZstdFormat.MAX_HUFFMAN_BITS
import org.molap.compression.ZstdFormat.MAX_LOGS
import org.molap.compression.ZstdFormat.MAX_SYMBOLS
import org.molap.compression.ZstdFormat.MAX_WEIGHT_LOG
import org.molap.compression.ZstdFormat.ML_BASE
import org.molap.compression.ZstdFormat.ML_BITS
import kotlin.math.log2

/**
 * Compresses data with Zstandard (RFC 8878) in common code, for the pages of the Parquet files written with the codec
 * ZSTD on every platform.
 *
 * The input is whole in memory and becomes one frame, which gives the content size and has no checksum, of blocks of
 * 128 KB. The matches are searched in all of the input before them (up to 2^windowLog bytes back) and coded with the
 * three repeat offsets of the format; the literals are Huffman coded, in one stream or four, with a new table or that
 * of the previous block, and the literal lengths, offsets and match lengths FSE coded with the predefined distribution,
 * a new one or the previous one, whichever costs the least. A block that does not shrink is stored raw, and one of a
 * single byte repeated as RLE. By level:
 * - 1, 2: a hash table of the positions (hashes of 6 and 5 bytes) and greedy matching, which skips faster and faster
 *   over what does not match;
 * - 3, 4: a table of hashes of 8 bytes and one of 5 bytes, the long matches first (they find the repeated values of
 *   the columns);
 * - 5 to 22: hash chains, of 8 to 4096 candidates: greedy matching (5), lazy (6, 7: a match is given up when the next
 *   position has a better one, as zstd scores them), then lazy over two positions.
 * There is no optimal parsing (zstd's btopt and btultra, from its level 16), so the highest levels are smaller than
 * zstd's lazy ones but larger than its own.
 */
internal object ZstdEncoder {
    const val MAX_LEVEL = 22

    /** Compresses bytes[offset, offset + length) into one zstd frame at [level] 1..22. */
    fun compress(bytes: ByteArray, offset: Int, length: Int, level: Int): ByteArray {
        if (offset < 0 || length < 0 || offset > bytes.size - length) {
            throw IndexOutOfBoundsException("Range [$offset, $offset + $length) out of bounds for length ${bytes.size}")
        }
        require(level in 1..MAX_LEVEL) { "Invalid zstd level: $level" }
        return Compressor(bytes, offset, length, level).compress()
    }

    // The match finders
    private const val FAST = 0
    private const val DOUBLE_FAST = 1
    private const val GREEDY = 2
    private const val LAZY = 3
    private const val LAZY2 = 4

    /**
     * The configuration of each level: window log, hash log (of the 8 bytes for DOUBLE_FAST), chain log (the log of the
     * table of the short hashes for DOUBLE_FAST), log of the candidates, hashed bytes, length good enough, match finder.
     */
    private val LEVELS = arrayOf(
        intArrayOf(19, 15, 0, 0, 6, 0, FAST),
        intArrayOf(20, 17, 0, 0, 6, 0, FAST),
        intArrayOf(21, 17, 16, 0, 5, 0, DOUBLE_FAST),
        intArrayOf(21, 18, 18, 0, 5, 0, DOUBLE_FAST),
        intArrayOf(21, 19, 18, 3, 6, 32, GREEDY),
        intArrayOf(21, 19, 18, 3, 6, 48, LAZY),
        intArrayOf(21, 20, 19, 4, 6, 64, LAZY),
        intArrayOf(21, 20, 19, 4, 6, 64, LAZY2),
        intArrayOf(22, 21, 20, 5, 6, 96, LAZY2),
        intArrayOf(22, 20, 20, 5, 5, 128, LAZY2),
        intArrayOf(22, 21, 20, 6, 5, 128, LAZY2),
        intArrayOf(22, 21, 21, 6, 5, 256, LAZY2),
        intArrayOf(22, 21, 21, 7, 5, 256, LAZY2),
        intArrayOf(22, 22, 21, 7, 5, 256, LAZY2),
        intArrayOf(22, 22, 22, 8, 5, 256, LAZY2),
        intArrayOf(23, 22, 22, 8, 5, 384, LAZY2),
        intArrayOf(23, 22, 22, 9, 5, 512, LAZY2),
        intArrayOf(23, 22, 23, 9, 5, 512, LAZY2),
        intArrayOf(23, 22, 23, 10, 5, 1024, LAZY2),
        intArrayOf(24, 23, 23, 10, 5, 1024, LAZY2),
        intArrayOf(24, 23, 24, 11, 5, 2048, LAZY2),
        intArrayOf(24, 23, 24, 12, 5, 4096, LAZY2),
    )

    /** The skips over the positions without a match grow by one every 2^SEARCH_STRENGTH positions (zstd's kSearchStrength). */
    private const val SEARCH_STRENGTH = 8
    private const val PRIME_4 = -1640531535 // 0x9E3779B1
    private const val PRIME_5 = -2048144777 // 0x85EBCA77
    private const val PRIME_8 = -1028477379 // 0xC2B2AE3D

    // The block types and literals types, and the modes of the sequence tables
    private const val RAW = 0
    private const val RLE = 1
    private const val COMPRESSED = 2
    private const val TREELESS = 3
    private const val PREDEFINED = 0
    private const val REPEAT = 3

    // The kinds of sequence codes
    private const val LL = 0
    private const val OF = 1
    private const val ML = 2

    /** The fewest literals Huffman coded with a new table, and with that of the previous block (zstd's). */
    private const val MIN_HUFFMAN_LITERALS = 64
    private const val MIN_TREELESS_LITERALS = 8

    /** The literals in 4 streams from that many (zstd's), so that they decode in parallel. */
    private const val FOUR_STREAMS = 256

    private val LOG2 = DoubleArray(1025) { if (it == 0) 0.0 else log2(it.toDouble()) }

    /** The codes of the literal lengths below 64 and of the match lengths below 131 (the codes above go by powers of 2). */
    private val LL_CODES = IntArray(64) { v -> LL_BASE.indexOfLast { it <= v } }
    private val ML_CODES = IntArray(128) { v -> ML_BASE.indexOfLast { it <= v + 3 } }

    private val PREDEFINED_ENCODERS = Array(3) { kind ->
        val distribution = ZstdFormat.DEFAULT_DISTRIBUTIONS[kind]
        FseEncoder(ZstdFormat.DEFAULT_LOGS[kind], distribution.size).build(distribution, distribution.size - 1, ZstdFormat.DEFAULT_LOGS[kind])
    }

    private fun floorLog2(x: Int): Int = 31 - x.countLeadingZeroBits()

    private fun llCode(literalLength: Int): Int = if (literalLength < 64) LL_CODES[literalLength] else floorLog2(literalLength) + 19

    private fun mlCode(matchLength: Int): Int {
        val base = matchLength - 3
        return if (base < 128) ML_CODES[base] else floorLog2(base) + 36
    }

    /** The table log of an FSE distribution of [total] symbols up to [maxSymbol] (zstd's FSE_optimalTableLog). */
    private fun tableLog(maxLog: Int, total: Int, maxSymbol: Int): Int {
        var log = maxLog
        val maxBitsSource = floorLog2(total - 1) - 2
        val minBits = minOf(floorLog2(total) + 1, floorLog2(maxSymbol) + 2)
        if (maxBitsSource < log) log = maxBitsSource
        if (minBits > log) log = minBits
        return log.coerceIn(5, maxLog)
    }

    /**
     * Sets [norm] to the [counts] of the symbols up to [maxSymbol] (adding up to [total]) scaled to 2^[log], each present
     * symbol at least 1: rounded, then corrected one by one where it costs the least bits.
     */
    private fun normalize(counts: IntArray, maxSymbol: Int, total: Int, log: Int, norm: IntArray) {
        val size = 1 shl log
        val scale = size.toDouble() / total
        var sum = 0
        for (s in 0..maxSymbol) {
            val c = counts[s]
            val n = if (c == 0) 0 else maxOf(1, (c * scale + 0.5).toInt())
            norm[s] = n
            sum += n
        }
        while (sum < size) {
            var best = -1
            var bestGain = 0.0
            for (s in 0..maxSymbol) {
                val c = counts[s]
                if (c == 0) continue
                val n = norm[s]
                val gain = c * (LOG2[n + 1] - LOG2[n])
                if (best < 0 || gain > bestGain) {
                    best = s
                    bestGain = gain
                }
            }
            norm[best]++
            sum++
        }
        while (sum > size) {
            var best = -1
            var bestLoss = 0.0
            for (s in 0..maxSymbol) {
                val n = norm[s]
                if (n <= 1) continue
                val loss = counts[s] * (LOG2[n] - LOG2[n - 1])
                if (best < 0 || loss < bestLoss) {
                    best = s
                    bestLoss = loss
                }
            }
            norm[best]--
            sum--
        }
    }

    /** The bits of the symbols of [counts] up to [maxSymbol] with the distribution [norm] of 2^[log] states. */
    private fun bitsWith(norm: IntArray, log: Int, counts: IntArray, maxSymbol: Int): Double {
        var bits = 0.0
        for (s in 0..maxSymbol) {
            val c = counts[s]
            if (c == 0) continue
            val n = norm[s]
            if (n == 0) return Double.MAX_VALUE
            bits += c * (log - LOG2[if (n < 0) 1 else n])
        }
        return bits
    }

    /**
     * Writes the description of the FSE distribution [norm] of the symbols up to [maxSymbol] (RFC 8878 4.1.1) at [at]
     * of [dst] (zstd's FSE_writeNCount); returns its size.
     */
    private fun writeDistribution(norm: IntArray, maxSymbol: Int, log: Int, dst: ByteArray, at: Int): Int {
        val size = 1 shl log
        var o = at
        var buffer = log - 5
        var count = 4
        var remaining = size + 1
        var threshold = size
        var nbBits = log + 1
        var symbol = 0
        var previousIs0 = false
        while (symbol <= maxSymbol && remaining > 1) {
            if (previousIs0) {
                // The run of zero probabilities, by 2 bits (3 meaning that more follow)
                var from = symbol
                while (symbol <= maxSymbol && norm[symbol] == 0) symbol++
                check(symbol <= maxSymbol) { "Invalid FSE distribution" }
                while (symbol >= from + 24) {
                    from += 24
                    buffer = buffer or (0xFFFF shl count)
                    count += 16
                    while (count >= 8) {
                        dst[o++] = buffer.toByte()
                        buffer = buffer ushr 8
                        count -= 8
                    }
                }
                while (symbol >= from + 3) {
                    from += 3
                    buffer = buffer or (3 shl count)
                    count += 2
                }
                buffer = buffer or ((symbol - from) shl count)
                count += 2
            }
            // The count plus 1, in one bit less when small
            var value = norm[symbol++]
            val max = 2 * threshold - 1 - remaining
            remaining -= if (value < 0) -value else value
            value++
            if (value >= threshold) value += max
            buffer = buffer or (value shl count)
            count += if (value < max) nbBits - 1 else nbBits
            previousIs0 = value == 1
            while (remaining < threshold) {
                nbBits--
                threshold = threshold shr 1
            }
            while (count >= 8) {
                dst[o++] = buffer.toByte()
                buffer = buffer ushr 8
                count -= 8
            }
        }
        check(remaining == 1) { "Invalid FSE distribution" }
        if (count > 0) dst[o++] = buffer.toByte()
        return o - at
    }

    /** A forward bitstream written into [buffer] from [position], least significant bit first. */
    private class BitWriter {
        var buffer = ByteArray(0)
        var position = 0
        private var bits = 0
        private var count = 0

        fun start(buffer: ByteArray, position: Int) {
            this.buffer = buffer
            this.position = position
            bits = 0
            count = 0
        }

        /** Appends the [n] low bits of [value], [n] at most 24. */
        fun add(value: Int, n: Int) {
            bits = bits or ((value and ((1 shl n) - 1)) shl count)
            count += n
            while (count >= 8) {
                buffer[position++] = bits.toByte()
                bits = bits ushr 8
                count -= 8
            }
        }

        /** Ends the stream with a 1 bit, padded to a byte (the decoders find its end there); returns the position after it. */
        fun close(): Int {
            add(1, 1)
            if (count > 0) buffer[position++] = bits.toByte()
            bits = 0
            count = 0
            return position
        }
    }

    /**
     * An FSE encoding table (zstd's FSE_buildCTable): the states, as 2^log + the decoding state, are encoded backwards,
     * each symbol writing the low bits of the state and moving to one of the states that decode it.
     */
    private class FseEncoder(maxLog: Int, symbols: Int) {
        var log = 0
            private set
        var maxSymbol = -1
            private set

        /** The distribution, -1 for "less than 1". */
        val norm = IntArray(symbols)
        private val stateTable = IntArray(1 shl maxLog)
        private val deltaBits = IntArray(symbols)
        private val deltaState = IntArray(symbols)
        private val spread = IntArray(1 shl maxLog)
        private val cumulative = IntArray(symbols + 1)

        /** Builds the table of the distribution [normalized] of the symbols up to [maxSymbol], adding up to 2^[log]. */
        fun build(normalized: IntArray, maxSymbol: Int, log: Int): FseEncoder {
            this.log = log
            this.maxSymbol = maxSymbol
            normalized.copyInto(norm, 0, 0, maxSymbol + 1)
            val size = 1 shl log
            val mask = size - 1
            // The symbols "less than 1" take a cell each at the end; the others are spread over the rest, as decoders do
            var high = size - 1
            cumulative[0] = 0
            for (u in 1..maxSymbol + 1) {
                val n = norm[u - 1]
                if (n == -1) {
                    cumulative[u] = cumulative[u - 1] + 1
                    spread[high--] = u - 1
                } else {
                    cumulative[u] = cumulative[u - 1] + n
                }
            }
            val step = (size ushr 1) + (size ushr 3) + 3
            var position = 0
            for (s in 0..maxSymbol) {
                for (i in 0 until norm[s]) {
                    spread[position] = s
                    do position = (position + step) and mask while (position > high)
                }
            }
            check(position == 0) { "Invalid FSE distribution" }
            // The states of each symbol, in the order of their cells
            for (u in 0 until size) stateTable[cumulative[spread[u]]++] = size + u
            var total = 0
            for (s in 0..maxSymbol) {
                when (val n = norm[s]) {
                    0 -> deltaBits[s] = ((log + 1) shl 16) - size
                    -1, 1 -> {
                        deltaBits[s] = (log shl 16) - size
                        deltaState[s] = total - 1
                        total++
                    }
                    else -> {
                        val maxBitsOut = log - floorLog2(n - 1)
                        deltaBits[s] = (maxBitsOut shl 16) - (n shl maxBitsOut)
                        deltaState[s] = total - n
                        total += n
                    }
                }
            }
            return this
        }

        /** The table of a single symbol, which takes no bits (the RLE mode). */
        fun single(symbol: Int, scratch: IntArray): FseEncoder {
            scratch.fill(0, 0, symbol)
            scratch[symbol] = 1
            return build(scratch, symbol, 0)
        }

        /** The bits of the symbols of [counts] up to [maxSymbol], MAX_VALUE if one of them cannot be encoded. */
        fun bits(counts: IntArray, maxSymbol: Int): Double =
            if (maxSymbol > this.maxSymbol) Double.MAX_VALUE else bitsWith(norm, log, counts, maxSymbol)

        /** The first state, that of the last symbol: that of the most bits, which the decoders of the Huffman weights need. */
        fun initial(symbol: Int): Int {
            val delta = deltaBits[symbol]
            val nbBits = (delta + (1 shl 15)) ushr 16
            val value = (nbBits shl 16) - delta
            return stateTable[(value ushr nbBits) + deltaState[symbol]]
        }

        /** Encodes [symbol] before the one of [state]; returns the new state. */
        fun encode(out: BitWriter, state: Int, symbol: Int): Int {
            val nbBits = (state + deltaBits[symbol]) ushr 16
            out.add(state, nbBits)
            return stateTable[(state ushr nbBits) + deltaState[symbol]]
        }

        /** Writes the last state, the first that the decoder reads. */
        fun flush(out: BitWriter, state: Int) = out.add(state, log)
    }

    private class Compressor(private val input: ByteArray, private val start: Int, private val length: Int, level: Int) {
        private val end = start + length
        private val parameters = LEVELS[level - 1]
        private val strategy = parameters[6]
        private val windowLog = parameters[0]

        /** Whether the window is the whole content (the frame then needs no window size). */
        private val singleSegment = length <= (1 shl windowLog)
        private val maxDistance = if (singleSegment) length else 1 shl windowLog

        // The tables, no larger than the input needs
        private val sizeLog = if (!singleSegment) windowLog else if (length <= 1024) 10 else 32 - (length - 1).countLeadingZeroBits()
        private val hashLog = minOf(parameters[1], sizeLog + 1)
        private val chainLog = minOf(parameters[2], sizeLog)
        private val attempts = 1 shl parameters[3]
        private val minMatch = parameters[4]
        private val targetLength = parameters[5]
        private val lazyDepth = when (strategy) { LAZY -> 1; LAZY2 -> 2; else -> 0 }
        private val skipShift = when (level) { 1 -> 6; 2 -> 7; else -> SEARCH_STRENGTH }
        private val hashShift = 32 - hashLog
        private val shortShift = 32 - chainLog
        private val hashTable = IntArray(1 shl hashLog)

        /** The hash chains, or the table of the short hashes for DOUBLE_FAST. */
        private val chainTable = IntArray(if (strategy == FAST) 0 else 1 shl chainLog)
        private val chainMask = (1 shl chainLog) - 1

        /** The first position not in the hash chains yet. */
        private var nextToUpdate = start

        /** The distance of the match that [search] found. */
        private var foundDistance = 0

        // The repeat offsets, as the decoder has them
        private var rep0 = 1
        private var rep1 = 4
        private var rep2 = 8

        // The sequences of the block: literal length, match length and offset code (+ 3 for an offset, 1..3 a repeat)
        private val blockCapacity = maxOf(1, minOf(length, MAX_BLOCK_SIZE))
        private val literals = ByteArray(blockCapacity)
        private var literalCount = 0
        private val maxSequences = blockCapacity / 4 + 1
        private val literalLengths = IntArray(maxSequences)
        private val matchLengths = IntArray(maxSequences)
        private val offsets = IntArray(maxSequences)
        private val llCodes = ByteArray(maxSequences)
        private val ofCodes = ByteArray(maxSequences)
        private val mlCodes = ByteArray(maxSequences)
        private var sequenceCount = 0

        private var out = ByteArray(length + (length ushr 7) + 32)
        private var outSize = 0
        private val bits = BitWriter()

        // The Huffman table of the literals of the previous block (the decoder keeps it for the treeless literals), and the new one
        private val codeBuilder = CodeBuilder()
        private val literalCounts = IntArray(256)
        private var huffmanLengths = IntArray(256)
        private var huffmanCodes = IntArray(256)
        private var huffmanValid = false
        private var newLengths = IntArray(256)
        private var newCodes = IntArray(256)
        private var newHuffman = false
        private val ranks = IntArray(MAX_HUFFMAN_BITS + 2)
        private val treeBuffer = ByteArray(512)
        private val weights = IntArray(256)
        private val weightCounts = IntArray(MAX_HUFFMAN_BITS + 1)
        private val weightNorm = IntArray(MAX_HUFFMAN_BITS + 1)
        private val weightEncoder = FseEncoder(MAX_WEIGHT_LOG, MAX_HUFFMAN_BITS + 1)

        // The FSE tables of the sequences: those of the previous block (null when it cannot be repeated), two to build
        // the new ones in turn, those chosen for the block
        private val tables = arrayOfNulls<FseEncoder>(3)
        private val builtA = Array(3) { FseEncoder(MAX_LOGS[it], MAX_SYMBOLS[it] + 1) }
        private val builtB = Array(3) { FseEncoder(MAX_LOGS[it], MAX_SYMBOLS[it] + 1) }
        private val rleTables = Array(3) { FseEncoder(0, MAX_SYMBOLS[it] + 1) }
        private val chosen = arrayOfNulls<FseEncoder>(3)
        private val modes = IntArray(3)
        private val descriptions = Array(3) { ByteArray(128) }
        private val descriptionSizes = IntArray(3)
        private val sequenceCounts = IntArray(64)
        private val norm = IntArray(64)

        fun compress(): ByteArray {
            writeFrameHeader()
            if (length == 0) {
                ensure(3)
                putBlockHeader(outSize, true, RAW, 0)
                outSize += 3
            }
            var blockStart = start
            while (blockStart < end) {
                val blockEnd = minOf(end, blockStart + MAX_BLOCK_SIZE)
                compressBlock(blockStart, blockEnd, blockEnd == end)
                blockStart = blockEnd
            }
            return out.copyOf(outSize)
        }

        private fun ensure(extra: Int) {
            if (outSize + extra > out.size) out = out.copyOf(maxOf(outSize + extra, out.size + (out.size ushr 1)))
        }

        /** The magic number, the frame header descriptor, the window descriptor if needed, and the content size. */
        private fun writeFrameHeader() {
            ensure(14)
            putInt(ZstdFormat.MAGIC)
            val sizeFlag = if (singleSegment && length < 256) 0 else if (length in 256 until 65536 + 256) 1 else 2
            out[outSize++] = ((sizeFlag shl 6) or (if (singleSegment) 0x20 else 0)).toByte()
            if (!singleSegment) out[outSize++] = ((windowLog - 10) shl 3).toByte()
            when (sizeFlag) {
                0 -> out[outSize++] = length.toByte()
                1 -> {
                    out[outSize++] = (length - 256).toByte()
                    out[outSize++] = ((length - 256) ushr 8).toByte()
                }
                else -> putInt(length)
            }
        }

        private fun putInt(value: Int) {
            for (i in 0..3) out[outSize++] = (value ushr (8 * i)).toByte()
        }

        private fun putBlockHeader(at: Int, last: Boolean, type: Int, size: Int) {
            val header = (if (last) 1 else 0) or (type shl 1) or (size shl 3)
            out[at] = header.toByte()
            out[at + 1] = (header ushr 8).toByte()
            out[at + 2] = (header ushr 16).toByte()
        }

        private fun compressBlock(blockStart: Int, blockEnd: Int, last: Boolean) {
            val size = blockEnd - blockStart
            val first = input[blockStart]
            var run = true
            for (i in blockStart + 1 until blockEnd) {
                if (input[i] != first) {
                    run = false
                    break
                }
            }
            if (run) {
                ensure(4)
                putBlockHeader(outSize, last, RLE, size)
                outSize += 3
                out[outSize++] = first
                return
            }

            val r0 = rep0
            val r1 = rep1
            val r2 = rep2
            literalCount = 0
            sequenceCount = 0
            when (strategy) {
                FAST -> parseFast(blockStart, blockEnd)
                DOUBLE_FAST -> parseDoubleFast(blockStart, blockEnd)
                else -> parseLazy(blockStart, blockEnd)
            }

            val headerAt = outSize
            ensure(3)
            outSize += 3
            writeLiterals()
            writeSequences()
            val compressedSize = outSize - headerAt - 3
            if (compressedSize < size) {
                putBlockHeader(headerAt, last, COMPRESSED, compressedSize)
                // The decoder now has the tables of this block
                if (newHuffman) {
                    val lengths = huffmanLengths
                    huffmanLengths = newLengths
                    newLengths = lengths
                    val codes = huffmanCodes
                    huffmanCodes = newCodes
                    newCodes = codes
                    huffmanValid = true
                }
                if (sequenceCount > 0) for (kind in 0..2) tables[kind] = if (modes[kind] == RLE) null else chosen[kind]
            } else {
                // Stored: the decoder keeps its repeat offsets and tables
                rep0 = r0
                rep1 = r1
                rep2 = r2
                outSize = headerAt
                ensure(3 + size)
                putBlockHeader(outSize, last, RAW, size)
                outSize += 3
                input.copyInto(out, outSize, blockStart, blockEnd)
                outSize += size
            }
        }

        // Matching

        private fun read32(p: Int): Int {
            val b = input
            return (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or ((b[p + 2].toInt() and 0xFF) shl 16) or (b[p + 3].toInt() shl 24)
        }

        /** The hash of the [minMatch] bytes at [p], of 32 bits. */
        private fun hashBits(p: Int): Int {
            var h = read32(p) * PRIME_4
            if (minMatch > 4) {
                var more = input[p + 4].toInt() and 0xFF
                if (minMatch > 5) more = more or ((input[p + 5].toInt() and 0xFF) shl 8)
                h = h xor (more * PRIME_5)
            }
            return h
        }

        /** The hash of the [minMatch] bytes at [p] in [hashTable]. */
        private fun hash(p: Int): Int = hashBits(p) ushr hashShift

        /** The hash of the [minMatch] bytes at [p] in the table of the short hashes (DOUBLE_FAST). */
        private fun shortHash(p: Int): Int = hashBits(p) ushr shortShift

        /** The hash of the 8 bytes at [p] in [hashTable] (DOUBLE_FAST). */
        private fun longHash(p: Int): Int = ((read32(p) * PRIME_4) xor (read32(p + 4) * PRIME_8)) ushr hashShift

        /** The number of bytes from [from] equal to those from [p], up to [limit]. */
        private fun count(from: Int, p: Int, limit: Int): Int {
            val b = input
            val n = limit - p
            var i = 0
            while (i < n && b[from + i] == b[p + i]) i++
            return i
        }

        /** The first position a match at [p] may copy from. */
        private fun windowStart(p: Int): Int = maxOf(start, p - maxDistance)

        /** Adds the positions before [p] to the hash chains. */
        private fun insertUpTo(p: Int) {
            var q = nextToUpdate
            while (q < p) {
                val h = hash(q)
                chainTable[q and chainMask] = hashTable[h]
                hashTable[h] = q
                q++
            }
            if (p > nextToUpdate) nextToUpdate = p
        }

        /**
         * The length of the longest match at [p] (4 bytes at least, ending by [limit]) among the candidates of its hash
         * chain, 0 if none; its distance in [foundDistance].
         */
        private fun search(p: Int, limit: Int): Int {
            insertUpTo(p)
            val b = input
            val low = windowStart(p)
            val minChain = p - chainMask - 1
            val maxLength = limit - p
            var candidate = hashTable[hash(p)]
            var best = 3
            var n = attempts
            while (candidate >= low && n-- > 0) {
                // Only a match longer than the best can be better
                if (b[candidate + best] == b[p + best]) {
                    val length = count(candidate, p, limit)
                    if (length > best) {
                        best = length
                        foundDistance = p - candidate
                        if (length >= targetLength || length == maxLength) break
                    }
                }
                if (candidate <= minChain) break
                val next = chainTable[candidate and chainMask]
                if (next >= candidate) break
                candidate = next
            }
            return if (best >= 4) best else 0
        }

        /** The bits of an offset, for the scores of the matches: none for the last offset. */
        private fun offsetCost(distance: Int): Int = if (distance == rep0) 0 else floorLog2(distance + 3)

        /** Levels 3 to 22: the hash chains, greedy or lazy (zstd's ZSTD_compressBlock_lazy_generic). */
        private fun parseLazy(blockStart: Int, blockEnd: Int) {
            val limit = blockEnd - 8
            var anchor = blockStart
            var p = if (blockStart == start) blockStart + 1 else blockStart
            while (p < limit) {
                var matchLength = 0
                var distance = 0
                var matchStart = p + 1
                // The last offset at the next position
                val r = rep0
                if (p + 1 - r >= windowStart(p + 1) && read32(p + 1) == read32(p + 1 - r)) {
                    matchLength = 4 + count(p + 5 - r, p + 5, blockEnd)
                    distance = r
                }
                if (matchLength == 0 || lazyDepth > 0) {
                    val found = search(p, blockEnd)
                    if (found > matchLength) {
                        matchLength = found
                        distance = foundDistance
                        matchStart = p
                    }
                }
                if (matchLength == 0) {
                    p += 1 + ((p - anchor) ushr skipShift)
                    continue
                }
                // A better match at the next position (or the one after) is taken instead, then looked further from there
                var depth = 0
                while (depth < lazyDepth && p < limit) {
                    p++
                    depth++
                    val repeat = rep0
                    if (p - repeat >= windowStart(p) && read32(p) == read32(p - repeat)) {
                        val repeatLength = 4 + count(p + 4 - repeat, p + 4, blockEnd)
                        val weight = if (depth == 1) 3 else 4
                        if (repeatLength * weight > matchLength * weight - offsetCost(distance) + 1) {
                            matchLength = repeatLength
                            distance = repeat
                            matchStart = p
                        }
                    }
                    val found = search(p, blockEnd)
                    if (found > 0 && found * 4 - floorLog2(foundDistance + 3) > matchLength * 4 - offsetCost(distance) + (if (depth == 1) 4 else 7)) {
                        matchLength = found
                        distance = foundDistance
                        matchStart = p
                        depth = 0
                    }
                }
                // The bytes before that match too
                while (matchStart > anchor && matchStart - distance > start && input[matchStart - 1] == input[matchStart - 1 - distance]) {
                    matchStart--
                    matchLength++
                }
                storeSequence(anchor, matchStart, distance, matchLength)
                p = matchStart + matchLength
                anchor = p
                p = repeats(p, limit, blockEnd)
                anchor = p
            }
            appendLiterals(anchor, blockEnd)
        }

        /**
         * Stores the matches right at [p] with the offset before the last one (as repeat offset 1, without literals);
         * returns the position after them.
         */
        private fun repeats(from: Int, limit: Int, blockEnd: Int): Int {
            var p = from
            while (p < limit) {
                val r = rep1
                if (p - r < windowStart(p) || read32(p) != read32(p - r)) break
                val length = 4 + count(p + 4 - r, p + 4, blockEnd)
                if (strategy == FAST) {
                    hashTable[hash(p)] = p
                } else if (strategy == DOUBLE_FAST) {
                    hashTable[longHash(p)] = p
                    chainTable[shortHash(p)] = p
                }
                storeSequence(p, p, r, length)
                p += length
            }
            return p
        }

        /** Levels 1 and 2: one position by hash, greedy (zstd's ZSTD_compressBlock_fast). */
        private fun parseFast(blockStart: Int, blockEnd: Int) {
            val limit = blockEnd - 8
            val table = hashTable
            var anchor = blockStart
            var p = if (blockStart == start) blockStart + 1 else blockStart
            while (p < limit) {
                val h = hash(p)
                val candidate = table[h]
                table[h] = p
                var matchStart: Int
                val distance: Int
                var matchLength: Int
                val r = rep0
                if (p + 1 - r >= windowStart(p + 1) && read32(p + 1) == read32(p + 1 - r)) {
                    matchStart = p + 1
                    distance = r
                    matchLength = 4 + count(p + 5 - r, p + 5, blockEnd)
                } else if (candidate >= windowStart(p) && candidate < p && read32(candidate) == read32(p)) {
                    matchStart = p
                    distance = p - candidate
                    matchLength = 4 + count(candidate + 4, p + 4, blockEnd)
                    while (matchStart > anchor && matchStart - distance > start && input[matchStart - 1] == input[matchStart - 1 - distance]) {
                        matchStart--
                        matchLength++
                    }
                } else {
                    p += 1 + ((p - anchor) ushr skipShift)
                    continue
                }
                storeSequence(anchor, matchStart, distance, matchLength)
                p = matchStart + matchLength
                // Some positions of the match in the table
                if (matchStart + 2 < limit) table[hash(matchStart + 2)] = matchStart + 2
                if (p - 2 < limit) table[hash(p - 2)] = p - 2
                p = repeats(p, limit, blockEnd)
                anchor = p
            }
            appendLiterals(anchor, blockEnd)
        }

        /**
         * Levels 3 and 4: the positions by their hash of 8 bytes and by that of [minMatch] bytes, greedy, a long match
         * first, else a long one at the next position, else a short one (zstd's ZSTD_compressBlock_doubleFast).
         */
        private fun parseDoubleFast(blockStart: Int, blockEnd: Int) {
            val limit = blockEnd - 8
            val longTable = hashTable
            val shortTable = chainTable
            var anchor = blockStart
            var p = if (blockStart == start) blockStart + 1 else blockStart
            while (p < limit) {
                val hl = longHash(p)
                val hs = shortHash(p)
                val longCandidate = longTable[hl]
                val shortCandidate = shortTable[hs]
                longTable[hl] = p
                shortTable[hs] = p
                val low = windowStart(p)
                var matchStart: Int
                val distance: Int
                var matchLength: Int
                val r = rep0
                if (p + 1 - r >= windowStart(p + 1) && read32(p + 1) == read32(p + 1 - r)) {
                    matchStart = p + 1
                    distance = r
                    matchLength = 4 + count(p + 5 - r, p + 5, blockEnd)
                } else if (longCandidate >= low && longCandidate < p && read32(longCandidate) == read32(p) && read32(longCandidate + 4) == read32(p + 4)) {
                    matchStart = p
                    distance = p - longCandidate
                    matchLength = 8 + count(longCandidate + 8, p + 8, blockEnd)
                } else if (shortCandidate >= low && shortCandidate < p && read32(shortCandidate) == read32(p)) {
                    val h1 = longHash(p + 1)
                    val next = longTable[h1]
                    longTable[h1] = p + 1
                    if (next >= windowStart(p + 1) && next < p + 1 && read32(next) == read32(p + 1) && read32(next + 4) == read32(p + 5)) {
                        matchStart = p + 1
                        distance = p + 1 - next
                        matchLength = 8 + count(next + 8, p + 9, blockEnd)
                    } else {
                        matchStart = p
                        distance = p - shortCandidate
                        matchLength = 4 + count(shortCandidate + 4, p + 4, blockEnd)
                    }
                } else {
                    p += 1 + ((p - anchor) ushr skipShift)
                    continue
                }
                while (matchStart > anchor && matchStart - distance > start && input[matchStart - 1] == input[matchStart - 1 - distance]) {
                    matchStart--
                    matchLength++
                }
                storeSequence(anchor, matchStart, distance, matchLength)
                val searched = p
                p = matchStart + matchLength
                // Some positions of the match in the tables
                if (p <= limit) {
                    longTable[longHash(searched + 2)] = searched + 2
                    shortTable[shortHash(searched + 2)] = searched + 2
                    longTable[longHash(p - 2)] = p - 2
                    shortTable[shortHash(p - 1)] = p - 1
                }
                p = repeats(p, limit, blockEnd)
                anchor = p
            }
            appendLiterals(anchor, blockEnd)
        }

        /** Adds the literals in [anchor, matchStart) and a match of [distance], coded as the decoder will read it. */
        private fun storeSequence(anchor: Int, matchStart: Int, distance: Int, matchLength: Int) {
            val literalLength = matchStart - anchor
            input.copyInto(literals, literalCount, anchor, matchStart)
            literalCount += literalLength
            // One of the repeat offsets (those after the first, or the first less 1, without literals), or the offset + 3
            val offset = if (literalLength > 0) {
                when (distance) {
                    rep0 -> 1
                    rep1 -> 2
                    rep2 -> 3
                    else -> distance + 3
                }
            } else {
                when (distance) {
                    rep1 -> 1
                    rep2 -> 2
                    rep0 - 1 -> 3
                    else -> distance + 3
                }
            }
            if (offset > 3) {
                rep2 = rep1
                rep1 = rep0
                rep0 = distance
            } else {
                val index = if (literalLength == 0) offset else offset - 1
                if (index != 0) {
                    if (index != 1) rep2 = rep1
                    rep1 = rep0
                    rep0 = distance
                }
            }
            val i = sequenceCount++
            literalLengths[i] = literalLength
            matchLengths[i] = matchLength
            offsets[i] = offset
        }

        private fun appendLiterals(from: Int, to: Int) {
            input.copyInto(literals, literalCount, from, to)
            literalCount += to - from
        }

        // The literals section

        private fun writeLiterals() {
            val n = literalCount
            val lits = literals
            newHuffman = false
            ensure(n + 1024)
            if (n == 0) {
                writeRawHeader(RAW, 0)
                return
            }
            val counts = literalCounts
            counts.fill(0)
            for (i in 0 until n) counts[lits[i].toInt() and 0xFF]++
            var maxSymbol = 0
            var distinct = 0
            for (s in 0 until 256) {
                if (counts[s] > 0) {
                    maxSymbol = s
                    distinct++
                }
            }
            if (distinct == 1) {
                writeRawHeader(RLE, n)
                out[outSize++] = lits[0]
                return
            }

            // Huffman coded if it saves more than (zstd's) minimum gain, with a new table or that of the previous block
            val streams = if (n < FOUR_STREAMS) 1 else 4
            var best = rawHeaderSize(n) + n - ((n ushr 6) + 2)
            var choice = RAW
            var treeSize = 0
            var streamsSize = 0
            if (n >= MIN_HUFFMAN_LITERALS) {
                codeBuilder.build(counts, 256, MAX_HUFFMAN_BITS, newLengths)
                val maxBits = assignCodes(newLengths, maxSymbol, newCodes)
                val tree = writeTree(newLengths, maxSymbol, maxBits)
                if (tree > 0) {
                    val size = streamsSize(newLengths, n, streams)
                    val total = huffmanHeaderSize(n, tree + size, streams) + tree + size
                    if (total < best) {
                        best = total
                        choice = COMPRESSED
                        treeSize = tree
                        streamsSize = size
                    }
                }
            }
            if (huffmanValid && n >= MIN_TREELESS_LITERALS && (0..maxSymbol).all { counts[it] == 0 || huffmanLengths[it] > 0 }) {
                val size = streamsSize(huffmanLengths, n, streams)
                val total = huffmanHeaderSize(n, size, streams) + size
                if (total < best) {
                    choice = TREELESS
                    treeSize = 0
                    streamsSize = size
                }
            }
            when (choice) {
                RAW -> {
                    writeRawHeader(RAW, n)
                    lits.copyInto(out, outSize, 0, n)
                    outSize += n
                }
                COMPRESSED -> {
                    writeHuffmanLiterals(COMPRESSED, newLengths, newCodes, n, streams, treeSize, streamsSize)
                    newHuffman = true
                }
                else -> writeHuffmanLiterals(TREELESS, huffmanLengths, huffmanCodes, n, streams, 0, streamsSize)
            }
        }

        private fun rawHeaderSize(n: Int): Int = if (n < 32) 1 else if (n < 4096) 2 else 3

        /** The header of raw or RLE literals: the type and the number of literals, in 5, 12 or 20 bits. */
        private fun writeRawHeader(type: Int, n: Int) {
            when {
                n < 32 -> out[outSize++] = (type or (n shl 3)).toByte()
                n < 4096 -> {
                    val header = type or (1 shl 2) or (n shl 4)
                    out[outSize++] = header.toByte()
                    out[outSize++] = (header ushr 8).toByte()
                }
                else -> {
                    val header = type or (3 shl 2) or (n shl 4)
                    out[outSize++] = header.toByte()
                    out[outSize++] = (header ushr 8).toByte()
                    out[outSize++] = (header ushr 16).toByte()
                }
            }
        }

        private fun huffmanHeaderSize(n: Int, compressed: Int, streams: Int): Int =
            if (streams == 1 || (n <= 1023 && compressed <= 1023)) 3 else if (n <= 16383 && compressed <= 16383) 4 else 5

        /**
         * Sets the [codes] of the symbols up to [maxSymbol] for their code [lengths] as the decoders assign them: by weight
         * (the longest codes first), then by symbol. Returns the longest length.
         */
        private fun assignCodes(lengths: IntArray, maxSymbol: Int, codes: IntArray): Int {
            var maxBits = 0
            for (s in 0..maxSymbol) if (lengths[s] > maxBits) maxBits = lengths[s]
            ranks.fill(0)
            for (s in 0..maxSymbol) if (lengths[s] > 0) ranks[maxBits + 1 - lengths[s]]++
            var position = 0
            for (w in 1..maxBits) {
                val n = ranks[w]
                ranks[w] = position
                position += n shl (w - 1)
            }
            for (s in 0..maxSymbol) {
                val length = lengths[s]
                if (length == 0) continue
                val w = maxBits + 1 - length
                codes[s] = ranks[w] ushr (w - 1)
                ranks[w] += 1 shl (w - 1)
            }
            return maxBits
        }

        /**
         * Writes the description of the Huffman table into [treeBuffer]: the weights of the symbols before [maxSymbol]
         * (whose weight is implied), FSE compressed or 4 bits each, whichever is smaller. Returns its size, or -1 if it
         * cannot be described (more than 128 weights, not compressible).
         */
        private fun writeTree(lengths: IntArray, maxSymbol: Int, maxBits: Int): Int {
            val m = maxSymbol
            for (s in 0 until m) weights[s] = if (lengths[s] == 0) 0 else maxBits + 1 - lengths[s]
            var size = Int.MAX_VALUE
            if (m >= 2) {
                weightCounts.fill(0)
                var maxWeight = 0
                for (s in 0 until m) {
                    val w = weights[s]
                    weightCounts[w]++
                    if (w > maxWeight) maxWeight = w
                }
                // At least two different weights, so that the last state takes bits, which tells the decoders where the stream ends
                if (weightCounts.maxOrNull()!! < m) {
                    val log = tableLog(MAX_WEIGHT_LOG, m, maxWeight)
                    normalize(weightCounts, maxWeight, m, log, weightNorm)
                    val header = writeDistribution(weightNorm, maxWeight, log, treeBuffer, 1)
                    val encoder = weightEncoder.build(weightNorm, maxWeight, log)
                    // Two interleaved states, the first decoding the weights of even index; written from the last weight
                    val stream = bits
                    stream.start(treeBuffer, 1 + header)
                    var state1: Int
                    var state2: Int
                    if (m and 1 == 1) {
                        state1 = encoder.initial(weights[m - 1])
                        state2 = encoder.initial(weights[m - 2])
                    } else {
                        state2 = encoder.initial(weights[m - 1])
                        state1 = encoder.initial(weights[m - 2])
                    }
                    for (k in m - 3 downTo 0) {
                        if (k and 1 == 0) state1 = encoder.encode(stream, state1, weights[k]) else state2 = encoder.encode(stream, state2, weights[k])
                    }
                    encoder.flush(stream, state2)
                    encoder.flush(stream, state1)
                    val compressed = stream.close() - 1
                    if (compressed < 128) {
                        treeBuffer[0] = compressed.toByte()
                        size = 1 + compressed
                    }
                }
            }
            val direct = 1 + (m + 1) / 2
            if (m <= 128 && direct <= size) {
                treeBuffer[0] = (127 + m).toByte()
                for (i in 0 until (m + 1) / 2) {
                    val low = if (2 * i + 1 < m) weights[2 * i + 1] else 0
                    treeBuffer[1 + i] = ((weights[2 * i] shl 4) or low).toByte()
                }
                size = direct
            }
            return if (size == Int.MAX_VALUE) -1 else size
        }

        /** The size of the Huffman streams of the literals with the code [lengths], with the jump table of the 4 streams. */
        private fun streamsSize(lengths: IntArray, n: Int, streams: Int): Int {
            val lits = literals
            if (streams == 1) {
                var bits = 0
                for (i in 0 until n) bits += lengths[lits[i].toInt() and 0xFF]
                return bits / 8 + 1
            }
            val segment = (n + 3) / 4
            var size = 6
            var from = 0
            for (k in 0..3) {
                val to = if (k == 3) n else from + segment
                var bits = 0
                for (i in from until to) bits += lengths[lits[i].toInt() and 0xFF]
                size += bits / 8 + 1
                from = to
            }
            return size
        }

        private fun writeHuffmanLiterals(type: Int, lengths: IntArray, codes: IntArray, n: Int, streams: Int, treeSize: Int, streamsSize: Int) {
            // The header: type, size format, number of literals and compressed size, in 10, 14 or 18 bits each
            val compressed = treeSize + streamsSize
            val headerSize = huffmanHeaderSize(n, compressed, streams)
            val sizeFormat = if (streams == 1) 0 else headerSize - 2
            val fieldBits = when (headerSize) {
                3 -> 10
                4 -> 14
                else -> 18
            }
            val header = type.toLong() or (sizeFormat.toLong() shl 2) or (n.toLong() shl 4) or (compressed.toLong() shl (4 + fieldBits))
            for (i in 0 until headerSize) out[outSize++] = (header ushr (8 * i)).toByte()
            treeBuffer.copyInto(out, outSize, 0, treeSize)
            outSize += treeSize
            val begin = outSize
            if (streams == 1) {
                writeHuffmanStream(0, n, codes, lengths)
            } else {
                val jump = outSize
                outSize += 6
                val segment = (n + 3) / 4
                for (k in 0..3) {
                    val size = writeHuffmanStream(k * segment, if (k == 3) n else (k + 1) * segment, codes, lengths)
                    if (k < 3) {
                        out[jump + 2 * k] = size.toByte()
                        out[jump + 2 * k + 1] = (size ushr 8).toByte()
                    }
                }
            }
            check(outSize - begin == streamsSize) { "Wrong size of the Huffman streams" }
        }

        /** Writes the literals [from, to) backwards, so that the decoders, reading the stream from its end, get them forwards. */
        private fun writeHuffmanStream(from: Int, to: Int, codes: IntArray, lengths: IntArray): Int {
            val o = out
            val lits = literals
            var p = outSize
            var buffer = 0
            var count = 0
            var i = to - 1
            while (i >= from) {
                val s = lits[i].toInt() and 0xFF
                buffer = buffer or (codes[s] shl count)
                count += lengths[s]
                if (count >= 16) {
                    o[p++] = buffer.toByte()
                    o[p++] = (buffer ushr 8).toByte()
                    buffer = buffer ushr 16
                    count -= 16
                }
                i--
            }
            buffer = buffer or (1 shl count)
            count++
            while (count > 0) {
                o[p++] = buffer.toByte()
                buffer = buffer ushr 8
                count -= 8
            }
            val size = p - outSize
            outSize = p
            return size
        }

        // The sequences section

        private fun writeSequences() {
            val n = sequenceCount
            ensure(n * 12 + 512)
            val o = out
            when {
                n < 128 -> o[outSize++] = n.toByte()
                n < 0x7F00 -> {
                    o[outSize++] = ((n ushr 8) + 128).toByte()
                    o[outSize++] = n.toByte()
                }
                else -> {
                    o[outSize++] = 255.toByte()
                    o[outSize++] = (n - 0x7F00).toByte()
                    o[outSize++] = ((n - 0x7F00) ushr 8).toByte()
                }
            }
            if (n == 0) return
            for (i in 0 until n) {
                llCodes[i] = llCode(literalLengths[i]).toByte()
                mlCodes[i] = mlCode(matchLengths[i]).toByte()
                ofCodes[i] = floorLog2(offsets[i]).toByte()
            }
            chooseTable(LL, llCodes, n)
            chooseTable(OF, ofCodes, n)
            chooseTable(ML, mlCodes, n)
            o[outSize++] = ((modes[LL] shl 6) or (modes[OF] shl 4) or (modes[ML] shl 2)).toByte()
            for (kind in 0..2) {
                descriptions[kind].copyInto(o, outSize, 0, descriptionSizes[kind])
                outSize += descriptionSizes[kind]
            }

            // The sequences from the last, whose states the decoder ends with
            val ll = chosen[LL]!!
            val of = chosen[OF]!!
            val ml = chosen[ML]!!
            val stream = bits
            stream.start(o, outSize)
            val last = n - 1
            var llState = ll.initial(llCodes[last].toInt())
            var ofState = of.initial(ofCodes[last].toInt())
            var mlState = ml.initial(mlCodes[last].toInt())
            addExtraBits(last)
            for (i in last - 1 downTo 0) {
                ofState = of.encode(stream, ofState, ofCodes[i].toInt())
                mlState = ml.encode(stream, mlState, mlCodes[i].toInt())
                llState = ll.encode(stream, llState, llCodes[i].toInt())
                addExtraBits(i)
            }
            ml.flush(stream, mlState)
            of.flush(stream, ofState)
            ll.flush(stream, llState)
            outSize = stream.close()
        }

        /** The extra bits of a sequence, read by the decoder in the opposite order: offset, match length, literal length. */
        private fun addExtraBits(i: Int) {
            val stream = bits
            val llCode = llCodes[i].toInt()
            stream.add(literalLengths[i] - LL_BASE[llCode], LL_BITS[llCode])
            val mlCode = mlCodes[i].toInt()
            stream.add(matchLengths[i] - ML_BASE[mlCode], ML_BITS[mlCode])
            val ofCode = ofCodes[i].toInt()
            val extra = offsets[i] - (1 shl ofCode)
            if (ofCode > 24) {
                stream.add(extra, 16)
                stream.add(extra ushr 16, ofCode - 16)
            } else {
                stream.add(extra, ofCode)
            }
        }

        /**
         * Chooses how the decoder gets the table of a [kind] of codes, whichever costs the least: the predefined
         * distribution, that of the previous block, a single symbol (RLE) or a new distribution, then described in
         * [descriptions].
         */
        private fun chooseTable(kind: Int, codes: ByteArray, n: Int) {
            val counts = sequenceCounts
            counts.fill(0)
            for (i in 0 until n) counts[codes[i].toInt()]++
            var maxSymbol = 0
            var distinct = 0
            for (s in 0..MAX_SYMBOLS[kind]) {
                if (counts[s] > 0) {
                    maxSymbol = s
                    distinct++
                }
            }
            val predefined = PREDEFINED_ENCODERS[kind]
            var mode = PREDEFINED
            var table = predefined
            var cost = predefined.bits(counts, maxSymbol)
            descriptionSizes[kind] = 0
            val previous = tables[kind]
            if (previous != null && previous !== predefined) {
                val bits = previous.bits(counts, maxSymbol)
                if (bits < cost) {
                    mode = REPEAT
                    table = previous
                    cost = bits
                }
            }
            if (distinct == 1) {
                if (8.0 < cost) {
                    mode = RLE
                    table = rleTables[kind].single(maxSymbol, norm)
                    descriptions[kind][0] = maxSymbol.toByte()
                    descriptionSizes[kind] = 1
                }
            } else {
                val log = tableLog(MAX_LOGS[kind], n, maxSymbol)
                normalize(counts, maxSymbol, n, log, norm)
                val size = writeDistribution(norm, maxSymbol, log, descriptions[kind], 0)
                if (8.0 * size + bitsWith(norm, log, counts, maxSymbol) < cost) {
                    mode = COMPRESSED
                    table = (if (previous === builtA[kind]) builtB[kind] else builtA[kind]).build(norm, maxSymbol, log)
                    descriptionSizes[kind] = size
                }
            }
            modes[kind] = mode
            chosen[kind] = table
        }
    }
}
