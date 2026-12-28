/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * Written after zlib, (C) 1995-2026 Jean-loup Gailly and Mark Adler (zlib licence), of which this is an altered version,
 * and libdeflate, Copyright 2016 Eric Biggers, Copyright 2024 Google LLC (MIT licence):
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.compression

import kotlin.math.abs
import kotlin.math.floor

/**
 * Compresses data with DEFLATE (RFC 1951) and as gzip files (RFC 1952) in common code, as java.util.zip.Deflater does on
 * the JVM, for the pages of the Parquet files written in the browser.
 *
 * The matching is zlib's, with its configuration by level: LZ77 over a 32 KB window with hash chains, greedy up to level
 * 3 and lazy above. The blocks are chosen better than zlib's blocks of 16K symbols: they end where the kind of data
 * changes (libdeflate's heuristic) and, from level 4, they are split in halves, quarters... where that is smaller. Each
 * block is sent stored, with the fixed codes or with dynamic codes, whichever is the smallest, and the dynamic codes are
 * optimal for their length limit where zlib approximates them. The output is thus about as large as zlib's at the same
 * level on uniform data, and a few percent smaller on data that changes.
 */
object Deflate {
    /** Raw DEFLATE (RFC 1951) of bytes[offset, offset + length) at [level] 0 (stored) .. 9 (best), 6 by default as zlib. */
    fun deflateRaw(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, level: Int = 6): ByteArray {
        val deflater = Deflater(bytes, offset, length, level, 0)
        deflater.deflate()
        return deflater.out.copyOf(deflater.outSize)
    }

    /** A gzip member (RFC 1952: 10-byte header, mtime 0, OS 255, deflate data, CRC-32, ISIZE). */
    fun gzip(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, level: Int = 6): ByteArray {
        val deflater = Deflater(bytes, offset, length, level, GZIP_HEADER_SIZE)
        deflater.deflate()
        val size = deflater.outSize
        val result = deflater.out.copyOf(size + 8)
        result[0] = 0x1f
        result[1] = 0x8b.toByte()
        result[2] = 8 // deflate
        // No flags and no modification time; the extra flags tell the slowest and the fastest levels, as zlib
        result[8] = (if (level == 9) 2 else if (level < 2) 4 else 0).toByte()
        result[9] = 0xff.toByte() // unknown operating system
        writeInt(result, size, crc32(bytes, offset, length))
        writeInt(result, size + 4, length)
        return result
    }

    /** CRC-32 (IEEE) of bytes[offset, offset + length), continuing [crc] (0 to start). */
    fun crc32(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, crc: Int = 0): Int {
        checkRange(bytes, offset, length)
        val table = CRC_TABLE
        var c = crc.inv()
        var p = offset
        val end = offset + length
        // Slicing-by-8: eight bytes at a time, with a table for each of their positions
        while (end - p >= 8) {
            val one = c xor ((bytes[p].toInt() and 0xFF) or ((bytes[p + 1].toInt() and 0xFF) shl 8) or
                ((bytes[p + 2].toInt() and 0xFF) shl 16) or (bytes[p + 3].toInt() shl 24))
            val two = (bytes[p + 4].toInt() and 0xFF) or ((bytes[p + 5].toInt() and 0xFF) shl 8) or
                ((bytes[p + 6].toInt() and 0xFF) shl 16) or (bytes[p + 7].toInt() shl 24)
            c = table[7 * 256 + (one and 0xFF)] xor table[6 * 256 + ((one ushr 8) and 0xFF)] xor
                table[5 * 256 + ((one ushr 16) and 0xFF)] xor table[4 * 256 + (one ushr 24)] xor
                table[3 * 256 + (two and 0xFF)] xor table[2 * 256 + ((two ushr 8) and 0xFF)] xor
                table[256 + ((two ushr 16) and 0xFF)] xor table[two ushr 24]
            p += 8
        }
        while (p < end) c = table[(c xor bytes[p++].toInt()) and 0xFF] xor (c ushr 8)
        return c.inv()
    }

    private fun writeInt(bytes: ByteArray, at: Int, value: Int) {
        bytes[at] = value.toByte()
        bytes[at + 1] = (value ushr 8).toByte()
        bytes[at + 2] = (value ushr 16).toByte()
        bytes[at + 3] = (value ushr 24).toByte()
    }

    private const val GZIP_HEADER_SIZE = 10

    /** The eight tables of slicing-by-8, one after the other: the first is the classic byte-at-a-time table. */
    private val CRC_TABLE = IntArray(8 * 256).also { table ->
        for (n in 0 until 256) {
            var c = n
            repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 }
            table[n] = c
        }
        for (n in 256 until 8 * 256) {
            val c = table[n - 256]
            table[n] = (c ushr 8) xor table[c and 0xFF]
        }
    }
}

private fun checkRange(bytes: ByteArray, offset: Int, length: Int) {
    if (offset < 0 || length < 0 || offset > bytes.size - length) {
        throw IndexOutOfBoundsException("Range [$offset, $offset + $length) out of bounds for length ${bytes.size}")
    }
}

/**
 * Compresses [length] bytes of [input] from [start] into [out], from [reserve] (left for a header).
 *
 * The whole input is in memory, so the window does not slide: the hash chains hold positions in the input, and [prev]
 * is indexed by the position modulo the window size.
 */
private class Deflater(private val input: ByteArray, private val start: Int, length: Int, private val level: Int, reserve: Int) {
    private val end = start + length

    init {
        checkRange(input, start, length)
        require(level in 0..9) { "Invalid compression level: $level" }
    }

    // zlib's configuration for the level
    private val goodMatch = GOOD_MATCH[level]
    private val maxLazy = MAX_LAZY[level]
    private val niceMatch = NICE_MATCH[level]
    private val maxChain = MAX_CHAIN[level]

    var out = ByteArray(reserve + 64 + length / 3)
    var outSize = reserve
    private var bitBuffer = 0
    private var bitCount = 0

    // LZ77: the hash chains, smaller for small inputs as they must be cleared
    private val windowSize = minOf(WINDOW_SIZE, ceilPowerOfTwo(maxOf(length, 256)))
    private val windowMask = windowSize - 1
    private val hashShift = 32 - minOf(HASH_BITS, maxOf(8, log2(windowSize)))
    private val head = if (level == 0) IntArray(0) else IntArray(1 shl (32 - hashShift)).also { it.fill(-1) }
    private val prev = if (level == 0) IntArray(0) else IntArray(windowSize)
    private var matchStart = 0

    // The symbols being collected, fewer than the bytes: a literal byte, or a match as its distance shl 8 or its length - 3
    private val symbols = IntArray(if (level == 0) 0 else minOf(BLOCK_SYMBOLS, maxOf(length, 1)))
    private var symbolCount = 0
    private var blockStart = start
    private var blockEnd = start
    private val literalFrequencies = IntArray(LITERALS)
    private val distanceFrequencies = IntArray(DISTANCES)

    // The statistics deciding where blocks end: kinds of literals and of matches in the block and since the last check
    private val observations = IntArray(OBSERVATION_TYPES)
    private val newObservations = IntArray(OBSERVATION_TYPES)
    private var observationCount = 0
    private var newObservationCount = 0

    // The dynamic codes of the block
    private val codeBuilder = CodeBuilder()
    private val literalLengths = IntArray(LITERALS)
    private val literalCodes = IntArray(LITERALS)
    private val distanceLengths = IntArray(DISTANCES)
    private val distanceCodes = IntArray(DISTANCES)
    private val allLengths = IntArray(LITERALS + DISTANCES)
    private val runs = IntArray(LITERALS + DISTANCES)
    private val lengthFrequencies = IntArray(LENGTH_CODES)
    private val lengthLengths = IntArray(LENGTH_CODES)
    private val lengthCodes = IntArray(LENGTH_CODES)

    // The analysis of the symbols of a block (see analyze), and where the symbols collected are split in blocks: they are
    // counted by chunks of CHUNK symbols, the unit of the splits
    private var literalCount = 0
    private var distanceCount = 0
    private var lengthCount = 0
    private var runCount = 0
    // In bits, below 2^31 as a block has at most 65535 symbols of 258 bytes at most
    private var dynamicSize = 0
    private var fixedSize = 0
    private var storedSize = 0
    private val maxChunks = (symbols.size + CHUNK - 1) / CHUNK + 1
    private val histograms = IntArray(maxChunks * HISTOGRAM)
    private val chunkPositions = IntArray(maxChunks + 1)
    private var chunkCount = 0
    private val splits = IntArray(maxChunks)
    private var splitCount = 0

    fun deflate() {
        when {
            level == 0 -> {
                storedBlocks(start, end, true)
                return
            }
            level <= 3 -> deflateFast()
            else -> deflateSlow()
        }
        flushBlock(true)
        alignToByte()
    }

    // ---- LZ77

    private fun hash(p: Int): Int {
        val b = input
        val v = (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or ((b[p + 2].toInt() and 0xFF) shl 16)
        return (v * -0x61c88647) ushr hashShift
    }

    /** Inserts the string at [p] in its hash chain, returning the previous head of the chain or -1. */
    private fun insert(p: Int): Int {
        val h = hash(p)
        val previous = head[h]
        head[h] = p
        prev[p and windowMask] = previous
        return previous
    }

    /**
     * The length of the longest match at [p] longer than [prevLength] in the chain from [chainHead], at most 258 and
     * [lookahead], setting [matchStart] when one is found (zlib's longest_match).
     */
    private fun longestMatch(p: Int, chainHead: Int, prevLength: Int, lookahead: Int): Int {
        val maxLength = if (lookahead < MAX_MATCH) lookahead else MAX_MATCH
        var bestLength = prevLength
        if (bestLength >= maxLength) return bestLength
        var chain = if (prevLength >= goodMatch) maxChain shr 2 else maxChain
        val nice = if (niceMatch < maxLength) niceMatch else maxLength
        val b = input
        val prev = prev
        val windowMask = windowMask
        // The chains are followed while the positions remain in the window, whose slots of prev are intact
        val lowest = maxOf(p - WINDOW_SIZE, 0)
        val first = b[p]
        val second = b[p + 1]
        var scanEnd1 = b[p + bestLength - 1]
        var scanEnd = b[p + bestLength]
        var current = chainHead
        while (true) {
            if (b[current + bestLength] == scanEnd && b[current + bestLength - 1] == scanEnd1 &&
                b[current] == first && b[current + 1] == second
            ) {
                var length = 2
                while (length < maxLength && b[current + length] == b[p + length]) length++
                if (length > bestLength) {
                    matchStart = current
                    bestLength = length
                    if (length >= nice) break
                    scanEnd1 = b[p + length - 1]
                    scanEnd = b[p + length]
                }
            }
            if (current <= lowest || --chain == 0) break
            current = prev[current and windowMask]
            if (current < lowest) break
        }
        return bestLength
    }

    /** Greedy matching, inserting only the strings of the short matches (zlib's deflate_fast, levels 1 to 3). */
    private fun deflateFast() {
        var p = start
        while (p < end) {
            val lookahead = end - p
            var length = 0
            if (lookahead >= MIN_MATCH) {
                val chainHead = insert(p)
                if (chainHead >= 0 && p - chainHead <= WINDOW_SIZE) length = longestMatch(p, chainHead, MIN_MATCH - 1, lookahead)
            }
            if (length >= MIN_MATCH) {
                match(p, p - matchStart, length)
                if (length <= maxLazy && lookahead - length >= MIN_MATCH) {
                    for (q in p + 1 until p + length) insert(q)
                }
                p += length
            } else {
                literal(p)
                p++
            }
        }
    }

    /** Lazy matching: a match is kept only if the next position has no longer one (zlib's deflate_slow, levels 4 to 9). */
    private fun deflateSlow() {
        var p = start
        var matchAvailable = false
        var matchLength = MIN_MATCH - 1
        val maxInsert = end - MIN_MATCH
        while (p < end) {
            val lookahead = end - p
            val chainHead = if (lookahead >= MIN_MATCH) insert(p) else -1
            val prevLength = matchLength
            val prevMatch = matchStart
            matchLength = MIN_MATCH - 1
            if (chainHead >= 0 && prevLength < maxLazy && p - chainHead <= WINDOW_SIZE) {
                matchLength = longestMatch(p, chainHead, prevLength, lookahead)
                // A match of 3 far away costs more than its literals
                if (matchLength == MIN_MATCH && p - matchStart > TOO_FAR) matchLength = MIN_MATCH - 1
            }
            if (prevLength >= MIN_MATCH && matchLength <= prevLength) {
                match(p - 1, p - 1 - prevMatch, prevLength)
                val last = p + prevLength - 2
                var q = p + 1
                while (q <= last) {
                    if (q <= maxInsert) insert(q)
                    q++
                }
                p = last + 1
                matchAvailable = false
                matchLength = MIN_MATCH - 1
            } else if (matchAvailable) {
                literal(p - 1)
                p++
            } else {
                matchAvailable = true
                p++
            }
        }
        if (matchAvailable) literal(p - 1)
    }

    /** Adds the literal at [p] to the block. */
    private fun literal(p: Int) {
        val b = input[p].toInt() and 0xFF
        symbols[symbolCount++] = b
        blockEnd = p + 1
        newObservations[((b ushr 5) and 6) or (b and 1)]++
        if (++newObservationCount >= OBSERVATIONS_PER_CHECK) checkBlockEnd()
        if (symbolCount == BLOCK_SYMBOLS) flushBlock(false)
    }

    /** Adds the match at [p] to the block. */
    private fun match(p: Int, distance: Int, length: Int) {
        symbols[symbolCount++] = (distance shl 8) or (length - MIN_MATCH)
        blockEnd = p + length
        newObservations[if (length >= 9) 9 else 8]++
        if (++newObservationCount >= OBSERVATIONS_PER_CHECK) checkBlockEnd()
        if (symbolCount == BLOCK_SYMBOLS) flushBlock(false)
    }

    /**
     * Ends the block when the latest symbols differ too much from the previous ones of the block, so that each block
     * has codes for data of its own (libdeflate's heuristic).
     */
    private fun checkBlockEnd() {
        val blockLength = blockEnd - blockStart
        if (blockLength < MIN_BLOCK_LENGTH || end - blockEnd < MIN_BLOCK_LENGTH) return
        if (observationCount > 0) {
            // The sum of the differences of the probabilities, multiplied by both counts (in doubles, exact here and
            // faster than longs in JavaScript)
            val count = observationCount.toDouble()
            val newCount = newObservationCount.toDouble()
            var delta = 0.0
            for (i in 0 until OBSERVATION_TYPES) delta += abs(newObservations[i] * count - observations[i] * newCount)
            val items = observationCount + newObservationCount
            var cutoff = floor(newCount * 200 / 512) * count
            // Short blocks cost their codes: they must differ more
            if (blockLength < 10000 && items < 8192) cutoff += floor(cutoff * (8192 - items) / 8192)
            if (delta + (blockLength / 4096) * count >= cutoff) {
                flushBlock(false)
                return
            }
        }
        for (i in 0 until OBSERVATION_TYPES) {
            observations[i] += newObservations[i]
            newObservations[i] = 0
        }
        observationCount += newObservationCount
        newObservationCount = 0
    }

    // ---- Blocks

    /**
     * Sends the symbols collected, as one block or, from level 4, split in halves, quarters... down to chunks of
     * [CHUNK] symbols where that is smaller, each block in the smallest of the three block types.
     */
    private fun flushBlock(last: Boolean) {
        countChunks()
        splitCount = 0
        if (level >= 4 && chunkCount >= 2) partition(0, chunkCount)
        var from = 0
        for (i in 0..splitCount) {
            val to = if (i < splitCount) splits[i] else chunkCount
            analyze(from, to)
            writeBlock(from, to, last && to == chunkCount)
            from = to
        }
        symbolCount = 0
        blockStart = blockEnd
        observations.fill(0)
        newObservations.fill(0)
        observationCount = 0
        newObservationCount = 0
    }

    /** Counts the literals, lengths and distances of each chunk of [CHUNK] symbols, and where they start in the input. */
    private fun countChunks() {
        val symbols = symbols
        val histograms = histograms
        chunkCount = maxOf(1, (symbolCount + CHUNK - 1) / CHUNK)
        histograms.fill(0, 0, chunkCount * HISTOGRAM)
        var p = blockStart
        for (c in 0 until chunkCount) {
            chunkPositions[c] = p
            val base = c * HISTOGRAM
            for (i in c * CHUNK until minOf(c * CHUNK + CHUNK, symbolCount)) {
                val symbol = symbols[i]
                if (symbol < 256) {
                    histograms[base + symbol]++
                    p++
                } else {
                    val l = symbol and 0xFF
                    histograms[base + END_OF_BLOCK + 1 + LENGTH_CODE[l]]++
                    val d = (symbol ushr 8) - 1
                    histograms[base + LITERALS + (if (d < 256) DISTANCE_CODE[d] else DISTANCE_CODE[256 + (d ushr 7)])]++
                    p += l + MIN_MATCH
                }
            }
        }
        chunkPositions[chunkCount] = p
    }

    /** The size in bits of the best partition of chunks [from, to) in halves, adding where it splits to [splits]. */
    private fun partition(from: Int, to: Int): Int {
        val whole = analyze(from, to)
        if (to - from < 2) return whole
        val middle = (from + to) ushr 1
        val mark = splitCount
        val left = partition(from, middle)
        splits[splitCount++] = middle
        val split = left + partition(middle, to)
        if (split < whole) return split
        splitCount = mark
        return whole
    }

    /** Computes the codes of the chunks [from, to) and the size of each block type for them, returning the smallest. */
    private fun analyze(from: Int, to: Int): Int {
        val literalFrequencies = literalFrequencies
        val distanceFrequencies = distanceFrequencies
        histograms.copyInto(literalFrequencies, 0, from * HISTOGRAM, from * HISTOGRAM + LITERALS)
        histograms.copyInto(distanceFrequencies, 0, from * HISTOGRAM + LITERALS, from * HISTOGRAM + HISTOGRAM)
        for (c in from + 1 until to) {
            val base = c * HISTOGRAM
            for (s in 0 until LITERALS) literalFrequencies[s] += histograms[base + s]
            for (s in 0 until DISTANCES) distanceFrequencies[s] += histograms[base + LITERALS + s]
        }
        literalFrequencies[END_OF_BLOCK] = 1
        val bytes = chunkPositions[to] - chunkPositions[from]

        val builder = codeBuilder
        builder.build(literalFrequencies, LITERALS, MAX_BITS, literalLengths)
        builder.build(distanceFrequencies, DISTANCES, MAX_BITS, distanceLengths)
        var literalCount = LITERALS
        while (literalCount > 257 && literalLengths[literalCount - 1] == 0) literalCount--
        var distanceCount = DISTANCES
        while (distanceCount > 1 && distanceLengths[distanceCount - 1] == 0) distanceCount--
        this.literalCount = literalCount
        this.distanceCount = distanceCount
        // The code lengths of both codes, run-length encoded together
        literalLengths.copyInto(allLengths, 0, 0, literalCount)
        distanceLengths.copyInto(allLengths, literalCount, 0, distanceCount)
        runCount = runLengths(literalCount + distanceCount)
        lengthFrequencies.fill(0)
        for (i in 0 until runCount) lengthFrequencies[runs[i] and 31]++
        builder.build(lengthFrequencies, LENGTH_CODES, MAX_LENGTH_BITS, lengthLengths)
        var lengthCount = LENGTH_CODES
        while (lengthCount > 4 && lengthLengths[LENGTH_ORDER[lengthCount - 1]] == 0) lengthCount--
        this.lengthCount = lengthCount

        // The size of each block type, in bits
        var extra = 0
        for (c in 0 until 29) extra += literalFrequencies[END_OF_BLOCK + 1 + c] * LENGTH_EXTRA[c]
        for (c in 0 until DISTANCES) extra += distanceFrequencies[c] * DISTANCE_EXTRA[c]
        var dynamic = 3 + 5 + 5 + 4 + 3 * lengthCount + extra +
            2 * lengthFrequencies[16] + 3 * lengthFrequencies[17] + 7 * lengthFrequencies[18]
        for (s in 0 until LENGTH_CODES) dynamic += lengthFrequencies[s] * lengthLengths[s]
        var fixed = 3 + extra
        for (s in 0 until LITERALS) {
            val f = literalFrequencies[s]
            dynamic += f * literalLengths[s]
            fixed += f * FIXED_LITERAL_LENGTHS[s]
        }
        for (s in 0 until DISTANCES) {
            val f = distanceFrequencies[s]
            dynamic += f * distanceLengths[s]
            fixed += f * 5
        }
        val chunks = maxOf(1, (bytes + MAX_STORED - 1) / MAX_STORED)
        storedSize = 3 + ((8 - (bitCount + 3)) and 7) + (chunks - 1) * 8 + chunks * 32 + bytes * 8
        dynamicSize = dynamic
        fixedSize = fixed
        return minOf(storedSize, fixedSize, dynamicSize)
    }

    /** Sends the chunks [from, to) as analyzed by [analyze], in the smallest block type. */
    private fun writeBlock(fromChunk: Int, toChunk: Int, last: Boolean) {
        val lastBit = if (last) 1 else 0
        val from = fromChunk * CHUNK
        val to = minOf(toChunk * CHUNK, symbolCount)
        if (storedSize <= fixedSize && storedSize <= dynamicSize) {
            storedBlocks(chunkPositions[fromChunk], chunkPositions[toChunk], last)
        } else if (fixedSize <= dynamicSize) {
            putBits(lastBit or (1 shl 1), 3)
            writeSymbols(from, to, FIXED_LITERAL_CODES, FIXED_LITERAL_LENGTHS, FIXED_DISTANCE_CODES, FIXED_DISTANCE_LENGTHS)
        } else {
            putBits(lastBit or (2 shl 1), 3)
            putBits(literalCount - 257, 5)
            putBits(distanceCount - 1, 5)
            putBits(lengthCount - 4, 4)
            for (i in 0 until lengthCount) putBits(lengthLengths[LENGTH_ORDER[i]], 3)
            canonicalCodes(lengthLengths, LENGTH_CODES, lengthCodes)
            for (i in 0 until runCount) {
                val run = runs[i]
                val s = run and 31
                putBits(lengthCodes[s], lengthLengths[s])
                when (s) {
                    16 -> putBits(run ushr 5, 2)
                    17 -> putBits(run ushr 5, 3)
                    18 -> putBits(run ushr 5, 7)
                }
            }
            canonicalCodes(literalLengths, LITERALS, literalCodes)
            canonicalCodes(distanceLengths, DISTANCES, distanceCodes)
            writeSymbols(from, to, literalCodes, literalLengths, distanceCodes, distanceLengths)
        }
    }

    /**
     * Run-length encodes the first [count] code lengths of [allLengths] into [runs], as the code length symbol or its
     * repeat count shl 5, returning their number.
     */
    private fun runLengths(count: Int): Int {
        val lengths = allLengths
        var n = 0
        var i = 0
        while (i < count) {
            val value = lengths[i]
            var run = 1
            while (i + run < count && lengths[i + run] == value) run++
            i += run
            if (value == 0) {
                while (run >= 11) {
                    // Leaves at least 3 for a last repeat
                    val r = if (run in 139..140) run - 3 else minOf(run, 138)
                    runs[n++] = 18 or ((r - 11) shl 5)
                    run -= r
                }
                if (run >= 3) {
                    runs[n++] = 17 or ((run - 3) shl 5)
                    run = 0
                }
            } else {
                runs[n++] = value
                run--
                while (run >= 3) {
                    val r = minOf(run, 6)
                    runs[n++] = 16 or ((r - 3) shl 5)
                    run -= r
                }
            }
            while (run > 0) {
                runs[n++] = value
                run--
            }
        }
        return n
    }

    /** Sends symbols[from, to) and the end of the block with the codes given. */
    private fun writeSymbols(from: Int, to: Int, literalCodes: IntArray, literalLengths: IntArray, distanceCodes: IntArray, distanceLengths: IntArray) {
        // At most 48 bits by symbol: the capacity is ensured once, and the bit buffer is kept in local variables
        ensureCapacity(6 * (to - from) + 8)
        val symbols = symbols
        val out = out
        var o = outSize
        var buffer = bitBuffer
        var count = bitCount
        for (i in from until to) {
            val symbol = symbols[i]
            if (symbol < 256) {
                buffer = buffer or (literalCodes[symbol] shl count)
                count += literalLengths[symbol]
            } else {
                val l = symbol and 0xFF
                val code = LENGTH_CODE[l]
                val s = END_OF_BLOCK + 1 + code
                buffer = buffer or (literalCodes[s] shl count)
                count += literalLengths[s]
                val lengthExtra = LENGTH_EXTRA[code]
                if (lengthExtra != 0) {
                    if (count >= 16) {
                        out[o] = buffer.toByte()
                        out[o + 1] = (buffer ushr 8).toByte()
                        o += 2
                        buffer = buffer ushr 16
                        count -= 16
                    }
                    buffer = buffer or ((l - LENGTH_BASE[code]) shl count)
                    count += lengthExtra
                }
                if (count >= 16) {
                    out[o] = buffer.toByte()
                    out[o + 1] = (buffer ushr 8).toByte()
                    o += 2
                    buffer = buffer ushr 16
                    count -= 16
                }
                val d = (symbol ushr 8) - 1
                val distance = if (d < 256) DISTANCE_CODE[d] else DISTANCE_CODE[256 + (d ushr 7)]
                buffer = buffer or (distanceCodes[distance] shl count)
                count += distanceLengths[distance]
                val distanceExtra = DISTANCE_EXTRA[distance]
                if (distanceExtra != 0) {
                    if (count >= 16) {
                        out[o] = buffer.toByte()
                        out[o + 1] = (buffer ushr 8).toByte()
                        o += 2
                        buffer = buffer ushr 16
                        count -= 16
                    }
                    buffer = buffer or ((d - DISTANCE_BASE[distance]) shl count)
                    count += distanceExtra
                }
            }
            if (count >= 16) {
                out[o] = buffer.toByte()
                out[o + 1] = (buffer ushr 8).toByte()
                o += 2
                buffer = buffer ushr 16
                count -= 16
            }
        }
        outSize = o
        bitBuffer = buffer
        bitCount = count
        putBits(literalCodes[END_OF_BLOCK], literalLengths[END_OF_BLOCK])
    }

    /** Sends input[from, to) in stored blocks of at most 65535 bytes, the last one final if [last]. */
    private fun storedBlocks(from: Int, to: Int, last: Boolean) {
        var p = from
        do {
            val n = minOf(MAX_STORED, to - p)
            putBits(if (last && p + n == to) 1 else 0, 3)
            alignToByte()
            ensureCapacity(4 + n)
            out[outSize++] = n.toByte()
            out[outSize++] = (n ushr 8).toByte()
            out[outSize++] = n.inv().toByte()
            out[outSize++] = (n.inv() ushr 8).toByte()
            input.copyInto(out, outSize, p, p + n)
            outSize += n
            p += n
        } while (p < to)
    }

    // ---- Bits

    /** Appends the [n] bits (at most 16) of [value], least significant first. */
    private fun putBits(value: Int, n: Int) {
        bitBuffer = bitBuffer or (value shl bitCount)
        bitCount += n
        if (bitCount >= 16) {
            if (outSize + 2 > out.size) ensureCapacity(2)
            out[outSize] = bitBuffer.toByte()
            out[outSize + 1] = (bitBuffer ushr 8).toByte()
            outSize += 2
            bitBuffer = bitBuffer ushr 16
            bitCount -= 16
        }
    }

    private fun alignToByte() {
        ensureCapacity(2)
        while (bitCount > 0) {
            out[outSize++] = bitBuffer.toByte()
            bitBuffer = bitBuffer ushr 8
            bitCount -= 8
        }
        bitBuffer = 0
        bitCount = 0
    }

    private fun ensureCapacity(extra: Int) {
        if (outSize + extra > out.size) out = out.copyOf(maxOf(out.size + (out.size ushr 1), outSize + extra + 1024))
    }

    private companion object {
        const val WINDOW_SIZE = 32768
        const val HASH_BITS = 15
        const val MIN_MATCH = 3
        const val MAX_MATCH = 258
        const val TOO_FAR = 4096
        const val BLOCK_SYMBOLS = 65535
        const val OBSERVATION_TYPES = 10
        const val OBSERVATIONS_PER_CHECK = 512

        /** The bytes of a block, and those left after it, below which a block does not end on a change of the data. */
        const val MIN_BLOCK_LENGTH = 10000
        const val MAX_STORED = 65535
        const val END_OF_BLOCK = 256
        const val LITERALS = 286
        const val DISTANCES = 30
        const val LENGTH_CODES = 19
        const val MAX_BITS = 15
        const val MAX_LENGTH_BITS = 7
        const val CHUNK = 4096

        /** The literals and lengths, then the distances, of a chunk. */
        const val HISTOGRAM = LITERALS + DISTANCES

        // zlib's configuration table
        val GOOD_MATCH = intArrayOf(0, 4, 4, 4, 4, 8, 8, 8, 32, 32)
        val MAX_LAZY = intArrayOf(0, 4, 5, 6, 4, 16, 16, 32, 128, 258)
        val NICE_MATCH = intArrayOf(0, 8, 16, 32, 16, 32, 128, 128, 258, 258)
        val MAX_CHAIN = intArrayOf(0, 4, 8, 32, 16, 32, 128, 256, 1024, 4096)

        val LENGTH_ORDER = intArrayOf(16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15)
        val LENGTH_EXTRA = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0)
        val DISTANCE_EXTRA = intArrayOf(0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13)

        /** The first length - 3 of each length code. */
        val LENGTH_BASE = IntArray(29)

        /** The length code of each length - 3. */
        val LENGTH_CODE = IntArray(256)

        /** The first distance - 1 of each distance code. */
        val DISTANCE_BASE = IntArray(DISTANCES)

        /** The distance code of each distance - 1 below 256, then of each (distance - 1) shr 7 (zlib's _dist_code). */
        val DISTANCE_CODE = IntArray(512)

        init {
            var length = 0
            for (code in 0 until 28) {
                LENGTH_BASE[code] = length
                repeat(1 shl LENGTH_EXTRA[code]) { LENGTH_CODE[length++] = code }
            }
            // Length 258 has a code of its own
            LENGTH_BASE[28] = 255
            LENGTH_CODE[255] = 28
            var distance = 0
            for (code in 0 until 16) {
                DISTANCE_BASE[code] = distance
                repeat(1 shl DISTANCE_EXTRA[code]) { DISTANCE_CODE[distance++] = code }
            }
            distance = distance shr 7
            for (code in 16 until DISTANCES) {
                DISTANCE_BASE[code] = distance shl 7
                repeat(1 shl (DISTANCE_EXTRA[code] - 7)) { DISTANCE_CODE[256 + distance++] = code }
            }
        }

        val FIXED_LITERAL_LENGTHS = IntArray(288) { if (it < 144) 8 else if (it < 256) 9 else if (it < 280) 7 else 8 }
        val FIXED_LITERAL_CODES = IntArray(288).also { canonicalCodes(FIXED_LITERAL_LENGTHS, 288, it) }
        val FIXED_DISTANCE_LENGTHS = IntArray(DISTANCES) { 5 }
        val FIXED_DISTANCE_CODES = IntArray(DISTANCES).also { canonicalCodes(FIXED_DISTANCE_LENGTHS, DISTANCES, it) }

        /** The canonical codes of the [count] code [lengths], bit-reversed as they are sent least significant bit first. */
        fun canonicalCodes(lengths: IntArray, count: Int, codes: IntArray) {
            val lengthCounts = IntArray(MAX_BITS + 1)
            for (s in 0 until count) lengthCounts[lengths[s]]++
            lengthCounts[0] = 0
            val next = IntArray(MAX_BITS + 1)
            var code = 0
            for (bits in 1..MAX_BITS) {
                code = (code + lengthCounts[bits - 1]) shl 1
                next[bits] = code
            }
            for (s in 0 until count) {
                val length = lengths[s]
                if (length == 0) continue
                val c = next[length]++
                var reversed = 0
                for (i in 0 until length) reversed = reversed or (((c ushr i) and 1) shl (length - 1 - i))
                codes[s] = reversed
            }
        }

        fun ceilPowerOfTwo(n: Int): Int {
            var p = 1
            while (p < n) p = p shl 1
            return p
        }

        fun log2(powerOfTwo: Int): Int = 31 - powerOfTwo.countLeadingZeroBits()
    }
}

/**
 * Computes the lengths of optimal prefix codes limited in length: Huffman codes, or package-merge when they are too long,
 * reusing its arrays from one block to the next.
 */
internal class CodeBuilder {
    private val sorted = IntArray(MAX_SYMBOLS)
    private val leafSymbols = IntArray(MAX_SYMBOLS)
    private val leafWeights = IntArray(MAX_SYMBOLS)
    private val leafParents = IntArray(MAX_SYMBOLS)
    private val nodeWeights = IntArray(MAX_SYMBOLS)
    private val nodeParents = IntArray(MAX_SYMBOLS)
    private var previous = IntArray(2 * MAX_SYMBOLS)
    private var current = IntArray(2 * MAX_SYMBOLS)

    /** Whether each item of the list of each level is a leaf, or a package of two items of the next level. */
    private val leaves = BooleanArray(MAX_LEVELS * 2 * MAX_SYMBOLS)

    /**
     * Sets the first [count] [lengths] to those of an optimal code of at most [maxBits] bits for [frequencies] (each
     * below 2^22). A code always has two symbols at least, as zlib does, so that it is complete (as some decoders
     * require).
     */
    fun build(frequencies: IntArray, count: Int, maxBits: Int, lengths: IntArray) {
        var n = 0
        for (s in 0 until count) {
            lengths[s] = 0
            val f = frequencies[s]
            if (f != 0) sorted[n++] = (f shl 9) or s
        }
        if (n < 2) {
            val used = if (n == 1) sorted[0] and 0x1FF else 0
            lengths[used] = 1
            lengths[if (used == 0) 1 else 0] = 1
            return
        }
        sorted.sort(0, n)
        for (i in 0 until n) {
            leafSymbols[i] = sorted[i] and 0x1FF
            leafWeights[i] = sorted[i] ushr 9
        }
        if (huffman(n, maxBits, lengths)) return
        for (i in 0 until n) lengths[leafSymbols[i]] = 0
        packageMerge(n, maxBits, lengths)
    }

    /**
     * Sets the lengths of a Huffman code for the [n] sorted leaves, built with two queues (the leaves, and the nodes
     * in the order they are made), returning false if it is longer than [maxBits].
     */
    private fun huffman(n: Int, maxBits: Int, lengths: IntArray): Boolean {
        var leaf = 0
        var node = 0
        for (k in 0 until n - 1) {
            var weight = 0
            repeat(2) {
                if (leaf < n && (node >= k || leafWeights[leaf] <= nodeWeights[node])) {
                    weight += leafWeights[leaf]
                    leafParents[leaf++] = k
                } else {
                    weight += nodeWeights[node]
                    nodeParents[node++] = k
                }
            }
            nodeWeights[k] = weight
        }
        // The depths, from the root down, in the weights of the nodes
        val depths = nodeWeights
        depths[n - 2] = 0
        for (k in n - 3 downTo 0) depths[k] = depths[nodeParents[k]] + 1
        var max = 0
        for (i in 0 until n) {
            val length = depths[leafParents[i]] + 1
            lengths[leafSymbols[i]] = length
            if (length > max) max = length
        }
        return max <= maxBits
    }

    /** Sets the lengths of an optimal code of at most [maxBits] for the [n] sorted leaves (package-merge). */
    private fun packageMerge(n: Int, maxBits: Int, lengths: IntArray) {
        // An unlimited Huffman code is at most n - 1 bits long
        val levels = minOf(maxBits, n - 1)
        val stride = 2 * MAX_SYMBOLS
        // The deepest level only has leaves; each level above merges the leaves with the packages of the level below
        var size = n
        leafWeights.copyInto(previous, 0, 0, n)
        leaves.fill(true, (levels - 1) * stride, (levels - 1) * stride + n)
        for (level in levels - 1 downTo 1) {
            val packages = size / 2
            val base = (level - 1) * stride
            var i = 0
            var j = 0
            var o = 0
            while (i < n || j < packages) {
                if (j >= packages || (i < n && leafWeights[i] <= previous[2 * j] + previous[2 * j + 1])) {
                    current[o] = leafWeights[i++]
                    leaves[base + o] = true
                } else {
                    current[o] = previous[2 * j] + previous[2 * j + 1]
                    leaves[base + o] = false
                    j++
                }
                o++
            }
            size = o
            val swap = previous
            previous = current
            current = swap
        }
        // The 2n - 2 lightest items of the top level are selected, then the items of the packages selected below:
        // the length of a leaf is the number of levels where it is selected, and the lightest leaves are selected first
        var selected = 2 * n - 2
        for (level in 1..levels) {
            val base = (level - 1) * stride
            var leafCount = 0
            for (i in 0 until selected) if (leaves[base + i]) leafCount++
            for (i in 0 until leafCount) lengths[leafSymbols[i]]++
            selected = 2 * (selected - leafCount)
        }
    }

    private companion object {
        const val MAX_SYMBOLS = 286
        const val MAX_LEVELS = 15
    }
}
