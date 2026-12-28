/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * Written after Brotli, Copyright (c) 2009, 2010, 2013-2016 by the Brotli Authors (MIT licence):
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.compression

import kotlin.math.ln

/**
 * Compresses data with Brotli (RFC 7932) in common code, for the pages of the Parquet files written with the codec
 * BROTLI on every platform.
 *
 * The input is whole in memory: it is parsed into insert-and-copy commands, LZ77 over a window of up to 16 MB with the
 * distance cache of the format (the last four distances and their neighbours, cheaper to code), and the commands are
 * sent in meta-blocks with prefix codes built for them, or stored when that is smaller. By quality:
 * - 0 to 3: hash chains of 1 to 8 positions (hashes of 6 bytes), greedy matching, one code for each kind of symbol, in
 *   meta-blocks of 64 or 256 KB;
 * - 4 to 9: chains of 12 to 512 positions and lazy matching (a match is delayed while the next position has a match with
 *   a better score), brotli's scores of the matches; the literals coded by context, in the context mode (LSB6, MSB6,
 *   UTF8 or Signed) whose contexts cost the least, clustered into as many codes as pays; from 5, the postfix bits and
 *   direct codes of the distances that cost the least, and from 6 the distances coded by copy length;
 * - 10 and 11: binary trees finding the matches of each position for every length, and the cheapest commands for a
 *   model of the costs of the codes: those of a greedy parse at 10; at 11, also those of that parse and of all the bytes
 *   as literals, the parse estimated the smallest kept.
 * From quality 4, the input is parsed by segments of 4 MB, split into meta-blocks where separate codes cost less.
 */
internal object BrotliEncoder {
    /**
     * Compresses bytes[offset, offset + length) into a Brotli stream at [quality] 0 (fastest) .. 11 (smallest),
     * 5 by default, with a window of 2^[windowBits] bytes (10..24, 22 by default).
     */
    fun compress(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, quality: Int = 5, windowBits: Int = 22): ByteArray {
        if (offset < 0 || length < 0 || offset > bytes.size - length) {
            throw IndexOutOfBoundsException("Range [$offset, $offset + $length) out of bounds for length ${bytes.size}")
        }
        require(quality in 0..11) { "Invalid quality: $quality" }
        require(windowBits in 10..24) { "Invalid window bits: $windowBits" }
        return Compressor(bytes, offset, length, quality, windowBits).compress()
    }

    /** The bytes of the window that cannot be referenced (the decoders' ring buffer keeps them for its own use). */
    private const val WINDOW_GAP = 16
    private const val LITERALS = 256
    private const val COMMANDS = 704
    private const val MAX_DISTANCE_SYMBOLS = 16 + 120 + (48 shl 3)
    private const val LITERAL_CONTEXTS = 64
    private const val DISTANCE_CONTEXTS = 4
    private const val CODE_LENGTH_CODES = 18
    private const val MAX_BITS = 15
    private const val MAX_CODE_LENGTH_BITS = 5
    private const val MAX_META_BLOCK = 1 shl 24
    private const val HASH_MUL = 0x1E35A7BD

    /** The shortest copy found in the hash chains (copies at distances of the cache can be shorter). */
    private const val MIN_MATCH = 4

    // The scores of the matches (brotli's): 135 by byte copied, less 30 by bit of distance
    private const val LITERAL_SCORE = 135
    private const val DISTANCE_PENALTY = 30
    private const val SCORE_BASE = 1920
    private const val MIN_SCORE = SCORE_BASE + 100
    private const val LAST_DISTANCE_SCORE = SCORE_BASE + 15

    /** How much better the match at the next position must be for the current one to be delayed (lazy matching). */
    private const val LAZY_COST = 175

    // The optimal parse: the bytes parsed at once, the bytes compared and the nodes visited in the binary trees, an
    // unreachable cost
    private const val OPTIMAL_WINDOW = 1 shl 18
    private const val MAX_TREE_COMPARE = 128
    private const val MAX_TREE_DEPTH = 64
    private const val INFINITE = Int.MAX_VALUE / 2

    /** The offset of the distance of each short code from the distance of the cache it refers to. */
    private val SHORT_CODE_OFFSETS = intArrayOf(0, 0, 0, 0, -1, 1, -2, 2, -3, 3, -1, 1, -2, 2, -3, 3)

    // The split of segments in meta-blocks: the most chunks, the smallest chunk, the symbols of their histograms, the
    // estimated cost of a meta-block header
    private const val MAX_CHUNKS = 64
    private const val MIN_CHUNK = 1 shl 14
    private const val CHUNK_ALPHABET = LITERALS + COMMANDS + 64
    private const val META_BLOCK_COST = 2000.0

    /** A command without copy, the last one of a meta-block. */
    private const val NO_DISTANCE = -2

    /** A command whose distance is not in the cache: its distance symbol is computed from the distance. */
    private const val EXPLICIT_DISTANCE = -1

    // The configuration of the qualities: the positions tried in the hash chains, the length after which the search
    // stops, the distances of the cache tried, the bits of the hash, the input parsed before its meta-blocks are written
    private val MAX_CHAIN = intArrayOf(1, 2, 4, 8, 12, 20, 32, 64, 128, 512, 0, 0)
    private val NICE_LENGTH = intArrayOf(16, 32, 48, 64, 96, 128, 160, 192, 256, 512, 0, 0)
    private val CACHE_CANDIDATES = intArrayOf(1, 2, 4, 4, 4, 4, 4, 10, 10, 16, 16, 16)
    private val HASH_BITS = intArrayOf(14, 14, 15, 15, 16, 16, 16, 17, 17, 17, 17, 17)
    private val HASH_LENGTH = intArrayOf(6, 6, 6, 6, 6, 6, 6, 6, 5, 5, 4, 4)
    private val SEGMENT_BITS = intArrayOf(16, 16, 18, 18, 22, 22, 22, 22, 22, 22, 22, 22)

    private val INSERT_BASE = intArrayOf(0, 1, 2, 3, 4, 5, 6, 8, 10, 14, 18, 26, 34, 50, 66, 98, 130, 194, 322, 578, 1090, 2114, 6210, 22594)
    private val INSERT_EXTRA = intArrayOf(0, 0, 0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 7, 8, 9, 10, 12, 14, 24)
    private val COPY_BASE = intArrayOf(2, 3, 4, 5, 6, 7, 8, 9, 10, 12, 14, 18, 22, 30, 38, 54, 70, 102, 134, 198, 326, 582, 1094, 2118)
    private val COPY_EXTRA = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 7, 8, 9, 10, 24)

    /** The first insert-and-copy symbol of each cell of 8 insert codes by 8 copy codes, with an explicit distance. */
    private val CELL_BASE = intArrayOf(128, 192, 384, 256, 320, 512, 448, 576, 640)

    /** The order in which the lengths of the code of the code lengths are sent. */
    private val STORAGE_ORDER = intArrayOf(1, 2, 3, 4, 0, 5, 17, 6, 16, 7, 8, 9, 10, 11, 12, 13, 14, 15)

    /** The fixed code of the lengths of the code of the code lengths (0 to 5), as sent, and its lengths. */
    private val CODE_LENGTH_CODE_SYMBOLS = intArrayOf(0, 7, 3, 2, 1, 15)
    private val CODE_LENGTH_CODE_BITS = intArrayOf(2, 4, 3, 2, 2, 4)

    // The context modes of the literals
    private const val CONTEXT_LSB6 = 0
    private const val CONTEXT_MSB6 = 1
    private const val CONTEXT_UTF8 = 2
    private const val CONTEXT_SIGNED = 3

    /** The context of the UTF8 mode for the last byte of the ASCII range (the RFC's Lut0). */
    private val UTF8_LAST = intArrayOf(
        0, 0, 0, 0, 0, 0, 0, 0, 0, 4, 4, 0, 0, 4, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        8, 12, 16, 12, 12, 20, 12, 16, 24, 28, 12, 12, 32, 12, 36, 12,
        44, 44, 44, 44, 44, 44, 44, 44, 44, 44, 32, 32, 24, 40, 28, 12,
        12, 48, 52, 52, 52, 48, 52, 52, 52, 48, 52, 52, 52, 52, 52, 48,
        52, 52, 52, 52, 52, 48, 52, 52, 52, 52, 52, 24, 12, 28, 12, 12,
        12, 56, 60, 60, 60, 56, 60, 60, 60, 56, 60, 60, 60, 60, 60, 56,
        60, 60, 60, 60, 60, 56, 60, 60, 60, 60, 60, 24, 12, 28, 12, 0,
    )

    /**
     * The contexts of the four modes: for mode m, the part of the last byte p1 at [512 m + p1] and that of the byte
     * before it p2 at [512 m + 256 + p2], to be or-ed.
     */
    private val CONTEXT_LUT = IntArray(4 * 512).also { lut ->
        for (p in 0 until 256) {
            lut[CONTEXT_LSB6 * 512 + p] = p and 63
            lut[CONTEXT_MSB6 * 512 + p] = p ushr 2
            lut[CONTEXT_UTF8 * 512 + p] = if (p < 128) UTF8_LAST[p] else if (p < 192) p and 1 else 2 + (p and 1)
            lut[CONTEXT_UTF8 * 512 + 256 + p] = when {
                p < 33 || p == 127 -> 0
                p in 48..57 || p in 65..90 -> 2
                p in 97..122 -> 3
                p < 128 -> 1
                p < 224 -> 0
                else -> 2
            }
            val signed = when {
                p == 0 -> 0
                p < 16 -> 1
                p < 64 -> 2
                p < 128 -> 3
                p < 192 -> 4
                p < 240 -> 5
                p < 255 -> 6
                else -> 7
            }
            lut[CONTEXT_SIGNED * 512 + p] = signed shl 3
            lut[CONTEXT_SIGNED * 512 + 256 + p] = signed
        }
    }

    /** log2 of 0 .. 255 (0 for 0). */
    private val LOG2_TABLE = DoubleArray(256) { if (it == 0) 0.0 else ln(it.toDouble()) / ln(2.0) }
    private val INVERSE_LN2 = 1.0 / ln(2.0)

    private fun log2(v: Int): Double = if (v < 256) LOG2_TABLE[v] else ln(v.toDouble()) * INVERSE_LN2

    private fun log2Floor(v: Int): Int = 31 - v.countLeadingZeroBits()

    private fun insertLengthCode(insert: Int): Int = when {
        insert < 6 -> insert
        insert < 130 -> {
            val bits = log2Floor(insert - 2) - 1
            (bits shl 1) + ((insert - 2) ushr bits) + 2
        }
        insert < 2114 -> log2Floor(insert - 66) + 10
        insert < 6210 -> 21
        insert < 22594 -> 22
        else -> 23
    }

    private fun copyLengthCode(copy: Int): Int = when {
        copy < 10 -> copy - 2
        copy < 134 -> {
            val bits = log2Floor(copy - 6) - 1
            (bits shl 1) + ((copy - 6) ushr bits) + 4
        }
        copy < 2118 -> log2Floor(copy - 70) + 12
        else -> 23
    }

    /** The insert-and-copy symbol of the codes, with the last distance implied (symbols 0 to 127) if [implicit]. */
    private fun commandSymbol(insertCode: Int, copyCode: Int, implicit: Boolean): Int {
        val low = ((insertCode and 7) shl 3) or (copyCode and 7)
        return if (implicit) {
            if (copyCode < 8) low else low or 64
        } else {
            CELL_BASE[(insertCode ushr 3) * 3 + (copyCode ushr 3)] or low
        }
    }

    /**
     * The short code (0 to 15) of [distance] given the last four distances [c0] (the last) to [c3], or
     * [EXPLICIT_DISTANCE] (brotli's choice among the codes that apply).
     */
    private fun shortCode(distance: Int, c0: Int, c1: Int, c2: Int, c3: Int): Int {
        if (distance == c0) return 0
        if (distance == c1) return 1
        val offset0 = distance + 3 - c0
        if (offset0 in 0..6) return (0x9750468 ushr (4 * offset0)) and 0xF
        val offset1 = distance + 3 - c1
        if (offset1 in 0..6) return (0xFDB1ACE ushr (4 * offset1)) and 0xF
        if (distance == c2) return 2
        if (distance == c3) return 3
        return EXPLICIT_DISTANCE
    }

    /**
     * The estimated size in bits of a code for histogram[offset, offset + size), and of the symbols it codes, summed
     * with histogram2[offset2, offset2 + size) unless offset2 < 0 (brotli's population cost).
     */
    private fun populationCost(histogram: IntArray, offset: Int, size: Int, histogram2: IntArray, offset2: Int, scratch: IntArray): Double {
        var count = 0
        var total = 0
        var s0 = 0
        var s1 = 0
        var s2 = 0
        var s3 = 0
        for (i in 0 until size) {
            val v = if (offset2 < 0) histogram[offset + i] else histogram[offset + i] + histogram2[offset2 + i]
            if (v > 0) {
                when (count) {
                    0 -> s0 = v
                    1 -> s1 = v
                    2 -> s2 = v
                    3 -> s3 = v
                }
                count++
                total += v
                if (count > 4) break
            }
        }
        when (count) {
            0, 1 -> return 12.0
            2 -> return 20.0 + total
            3 -> return 28.0 + 2.0 * (s0 + s1 + s2) - maxOf(s0, maxOf(s1, s2))
            4 -> {
                // Sorted in decreasing order
                var a = s0
                var b = s1
                var c = s2
                var d = s3
                var t: Int
                if (a < b) { t = a; a = b; b = t }
                if (c < d) { t = c; c = d; d = t }
                if (a < c) { t = a; a = c; c = t }
                if (b < d) { t = b; b = d; d = t }
                if (b < c) { t = b; b = c; c = t }
                val h23 = c + d
                return 37.0 + 3.0 * h23 + 2.0 * (a + b) - maxOf(h23, a)
            }
        }
        // The entropy of the symbols, and an estimate of the code of their code lengths
        total = 0
        for (i in 0 until size) total += if (offset2 < 0) histogram[offset + i] else histogram[offset + i] + histogram2[offset2 + i]
        val log2Total = log2(total)
        var bits = 0.0
        var maxDepth = 1
        val depthHistogram = scratch
        depthHistogram.fill(0, 0, CODE_LENGTH_CODES)
        var i = 0
        while (i < size) {
            val v = if (offset2 < 0) histogram[offset + i] else histogram[offset + i] + histogram2[offset2 + i]
            if (v > 0) {
                val log2p = log2Total - log2(v)
                var depth = (log2p + 0.5).toInt()
                // A prefix code takes at least one bit by symbol
                bits += if (log2p >= 1.0) v * log2p else v.toDouble()
                if (depth > 15) depth = 15
                if (depth > maxDepth) maxDepth = depth
                depthHistogram[depth]++
                i++
            } else {
                var reps = 1
                while (i + reps < size &&
                    (if (offset2 < 0) histogram[offset + i + reps] else histogram[offset + i + reps] + histogram2[offset2 + i + reps]) == 0
                ) reps++
                i += reps
                if (i == size) break // the last zeros are implicit
                if (reps < 3) {
                    depthHistogram[0] += reps
                } else {
                    reps -= 2
                    while (reps > 0) {
                        depthHistogram[17]++
                        bits += 3
                        reps = reps ushr 3
                    }
                }
            }
        }
        bits += 18 + 2 * maxDepth
        bits += bitsEntropy(depthHistogram, 0, CODE_LENGTH_CODES)
        return bits
    }

    /** The entropy in bits of the symbols of histogram[offset, offset + size), at least one bit by symbol. */
    private fun bitsEntropy(histogram: IntArray, offset: Int, size: Int): Double {
        var sum = 0
        var bits = 0.0
        for (i in offset until offset + size) {
            val v = histogram[i]
            if (v > 0) {
                sum += v
                bits -= v * log2(v)
            }
        }
        if (sum > 0) bits += sum * log2(sum)
        return if (bits < sum) sum.toDouble() else bits
    }

    private fun ceilPowerOfTwo(n: Int): Int {
        var p = 1
        while (p < n) p = p shl 1
        return p
    }

    /**
     * Compresses [length] bytes of [input] from [start].
     *
     * The whole input is in memory, so the window does not slide: the hash chains hold positions in the input, and their
     * links are indexed by the position modulo the window size.
     */
    private class Compressor(
        private val input: ByteArray,
        private val start: Int,
        private val length: Int,
        private val quality: Int,
        requestedWindowBits: Int,
    ) {
        private val end = start + length

        /** The window: as requested, or smaller when the input is (the decoders then allocate less). */
        private val windowBits: Int
        private val maxBackward: Int

        /** The farthest copies looked for in the hash chains: up to quality 6, those of a window of 1 MB, faster. */
        private val maxSearch: Int

        init {
            var bits = 10
            while (bits < requestedWindowBits && (1 shl bits) - WINDOW_GAP < length) bits++
            windowBits = bits
            maxBackward = (1 shl bits) - WINDOW_GAP
            maxSearch = if (quality <= 6) minOf(maxBackward, (1 shl 20) - WINDOW_GAP) else maxBackward
        }

        // ---- Output

        private var out = ByteArray(minOf(length, 1 shl 22) / 2 + 1024)
        private var outSize = 0
        private var bitBuffer = 0

        /** The bits in [bitBuffer], fewer than 8 between calls. */
        private var bitCount = 0

        // ---- LZ77

        private val maxChain = MAX_CHAIN[quality]
        private val hashLength = HASH_LENGTH[quality]
        private val niceLength = NICE_LENGTH[quality]
        private val lazyMatching = quality >= 4
        private val cacheCandidates = CACHE_CANDIDATES[quality]
        private val segmentSize = minOf(1 shl SEGMENT_BITS[quality], MAX_META_BLOCK)
        private val windowSize = minOf(1 shl windowBits, ceilPowerOfTwo(maxOf(length, 16)))
        private val windowMask = windowSize - 1
        private val hashBits = minOf(HASH_BITS[quality], maxOf(10, log2Floor(windowSize) + 1))
        private val hashShift = 32 - hashBits
        private val optimal = quality >= 10

        /** The hash chains: the last position of each hash, and the previous position of each position of the window. */
        private val head = IntArray(if (optimal) 0 else 1 shl hashBits).also { it.fill(-1) }
        private val prev = IntArray(if (optimal) 0 else windowSize)

        /** The binary trees: the root of each hash, and the two children of each position of the window. */
        private val buckets = IntArray(if (optimal) 1 shl hashBits else 0).also { it.fill(-1) }
        private val forest = IntArray(if (optimal) 2 * windowSize else 0)

        /** After a search: the length, distance and score of the best match. */
        private var bestLength = 0
        private var bestDistance = 0
        private var bestScore = 0

        /** The last four distances as the parse goes, the last one first, and the 16 distances of the short codes. */
        private val distanceCache = intArrayOf(4, 11, 15, 16)
        private val candidates = IntArray(16)

        /** The last four distances of the decoder after the meta-blocks written, and after the one being written. */
        private val streamCache = intArrayOf(4, 11, 15, 16)
        private val metaBlockCache = IntArray(4)

        // The commands parsed: the literals inserted, the bytes copied (0 for the last one of a meta-block when it only
        // inserts) and the distance of the copy
        private var commandInserts = IntArray(1024)
        private var commandCopies = IntArray(1024)
        private var commandDistances = IntArray(1024)
        private var commandCount = 0

        // ---- Meta-blocks

        // For each command: its insert-and-copy symbol, its short distance code (or EXPLICIT_DISTANCE / NO_DISTANCE),
        // its distance symbol (-1 if none is sent) and the extra bits of its distance
        private var commandSymbols = IntArray(0)
        private var commandShortCodes = IntArray(0)
        private var commandDistanceSymbols = IntArray(0)
        private var commandDistanceExtras = IntArray(0)

        // The parameters of the distance codes: postfix bits and direct codes, the size of the alphabet, the extra bits of
        // each symbol
        private var postfixBits = 0
        private var directCodes = 0
        private var distanceAlphabet = 16 + 48
        private val distanceExtraBits = IntArray(MAX_DISTANCE_SYMBOLS)

        // The literals: their context mode, the code of each context, their histograms by context in each mode
        private var literalContextMode = CONTEXT_LSB6
        private var literalTrees = 1
        private var literalCostEstimate = 0.0
        private val modeCosts = DoubleArray(4)
        private val literalContextMap = IntArray(LITERAL_CONTEXTS)
        private val literalTreeBase = IntArray(LITERAL_CONTEXTS)
        private var contextHistograms = IntArray(0)
        private val literalHistograms = IntArray(LITERAL_CONTEXTS * LITERALS)
        private val literalLengths = IntArray(LITERAL_CONTEXTS * LITERALS)
        private val literalCodes = IntArray(LITERAL_CONTEXTS * LITERALS)

        // The insert-and-copy commands
        private val commandHistogram = IntArray(COMMANDS)
        private val commandLengths = IntArray(COMMANDS)
        private val commandCodes = IntArray(COMMANDS)

        // The distances, by context (the copy length) then by code
        private var distanceTrees = 1
        private val distanceContextMap = IntArray(DISTANCE_CONTEXTS)
        private val distanceContextHistograms = IntArray(DISTANCE_CONTEXTS * MAX_DISTANCE_SYMBOLS)
        private val distanceHistograms = IntArray(DISTANCE_CONTEXTS * MAX_DISTANCE_SYMBOLS)
        private val distanceLengths = IntArray(DISTANCE_CONTEXTS * MAX_DISTANCE_SYMBOLS)
        private val distanceCodes = IntArray(DISTANCE_CONTEXTS * MAX_DISTANCE_SYMBOLS)

        // Prefix codes
        private val codeBuilder = CodeBuilder()
        private val tokens = IntArray(COMMANDS + 16)
        private val codeLengthHistogram = IntArray(CODE_LENGTH_CODES)
        private val codeLengthLengths = IntArray(CODE_LENGTH_CODES)
        private val codeLengthCodes = IntArray(CODE_LENGTH_CODES)
        private val lengthCounts = IntArray(MAX_BITS + 1)
        private val nextCodes = IntArray(MAX_BITS + 1)
        private val costScratch = IntArray(CODE_LENGTH_CODES)

        // Context maps
        private val mapSymbols = IntArray(LITERAL_CONTEXTS)
        private var mapRunPrefix = 0
        private val mapHistogram = IntArray(LITERAL_CONTEXTS + 16)
        private val mapLengths = IntArray(LITERAL_CONTEXTS + 16)
        private val mapCodes = IntArray(LITERAL_CONTEXTS + 16)
        private val moveToFront = IntArray(LITERAL_CONTEXTS)

        // Clustering
        private val clusterWork = IntArray(LITERAL_CONTEXTS * LITERALS)
        private val clusterCosts = DoubleArray(LITERAL_CONTEXTS)
        private val clusterIds = IntArray(LITERAL_CONTEXTS)
        private val clusterOwners = IntArray(LITERAL_CONTEXTS)
        private val clusterDeltas = DoubleArray(LITERAL_CONTEXTS * LITERAL_CONTEXTS)
        private val clusterNumbers = IntArray(LITERAL_CONTEXTS)
        private val clusterMap = IntArray(LITERAL_CONTEXTS)
        private var clusteredCost = 0.0

        // The split of the commands of a segment in meta-blocks: the first command and position of each chunk, the
        // histograms of the literals, insert-and-copy symbols and distance symbols of each chunk
        private val chunkCommands = IntArray(MAX_CHUNKS + 1)
        private val chunkPositions = IntArray(MAX_CHUNKS + 1)
        private var chunkHistograms = IntArray(0)
        private val rangeHistogram = IntArray(CHUNK_ALPHABET)
        private val leftHistogram = IntArray(CHUNK_ALPHABET)
        private val differenceHistogram = IntArray(CHUNK_ALPHABET)
        private val splits = IntArray(MAX_CHUNKS)
        private var splitCount = 0

        // ---- Optimal parse

        /** The copies longer than this are taken as found, without trying their shorter lengths. */
        private val maxOptimalLength = if (quality >= 11) 325 else 150

        /** The start positions tried for each copy: the command can insert the literals from any of them. */
        private val startCandidates = if (quality >= 11) 5 else 2

        // The matches of each position of the window: matchCounts[i] ints (pairs of length and distance, longer and
        // longer) in matchData from matchStarts[i]; -1 for the positions inside a long copy, which are not tried
        private var matchStarts = IntArray(0)
        private var matchCounts = IntArray(0)
        private var matchData = IntArray(0)

        // The nodes of the shortest path, by position in the window: the cost to reach it with a copy ending there, the
        // length and distance of that copy, the node where its command starts, and the distance cache after it
        private var nodeCosts = IntArray(0)
        private var nodeLengths = IntArray(0)
        private var nodeDistances = IntArray(0)
        private var nodeStarts = IntArray(0)
        private var nodeCaches = IntArray(0)
        private var nodePath = IntArray(0)
        private var literalPrefix = IntArray(0)

        // The best start positions so far: their node and cost less that of their literals, sorted
        private val queueNodes = IntArray(8)
        private val queueKeys = IntArray(8)
        private var queueSize = 0

        // The cost model, in 1/16 bits: of the literals by code, of the insert-and-copy and distance symbols
        private val literalCosts = IntArray(LITERAL_CONTEXTS * LITERALS)
        private val commandCosts = IntArray(COMMANDS)
        private val distanceCosts = IntArray(MAX_DISTANCE_SYMBOLS)

        // The best parse of a window at quality 11: its commands, the literals left after them, the distance cache
        private var candidateInserts = IntArray(0)
        private var candidateCopies = IntArray(0)
        private var candidateDistances = IntArray(0)
        private var candidateCount = 0
        private var candidateLeft = 0
        private val candidateCache = IntArray(4)
        private val savedCache = IntArray(4)

        fun compress(): ByteArray {
            writeWindowBits()
            if (length == 0) {
                putBits(3, 2) // ISLAST, ISLASTEMPTY
            } else {
                var p = start
                var stored = false
                while (p < end) {
                    val segmentEnd = if (end - p > segmentSize) p + segmentSize else end
                    streamCache.copyInto(distanceCache)
                    prepareCandidates()
                    commandCount = 0
                    if (optimal) parseOptimal(p, segmentEnd) else parseGreedy(p, segmentEnd)
                    stored = writeSegment(p, segmentEnd, segmentEnd == end)
                    p = segmentEnd
                }
                // A stored meta-block cannot be the last one
                if (stored) putBits(3, 2)
            }
            alignToByte()
            return out.copyOf(outSize)
        }

        // ---- LZ77 with hash chains

        private fun hash(p: Int): Int {
            val b = input
            val v = (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or
                ((b[p + 2].toInt() and 0xFF) shl 16) or (b[p + 3].toInt() shl 24)
            if (hashLength == 5 && p + 4 < end) return ((v * HASH_MUL) xor ((b[p + 4].toInt() and 0xFF) * 0x2E1A7B3)) ushr hashShift
            if (hashLength == 6 && p + 5 < end) return ((v * HASH_MUL) xor (((b[p + 4].toInt() and 0xFF) or ((b[p + 5].toInt() and 0xFF) shl 8)) * 0x2E1A7B3)) ushr hashShift
            return (v * HASH_MUL) ushr hashShift
        }

        private fun insert(p: Int) {
            val h = hash(p)
            prev[p and windowMask] = head[h]
            head[h] = p
        }

        /** The length of the match of the bytes at [p] with those at [q] before, at most [maxLength]. */
        private fun matchLength(q: Int, p: Int, maxLength: Int): Int {
            val b = input
            var n = 0
            while (n < maxLength && b[q + n] == b[p + n]) n++
            return n
        }

        /** Computes the distances of the 16 short codes from the last four distances. */
        private fun prepareCandidates() {
            val c = candidates
            val last = distanceCache[0]
            val second = distanceCache[1]
            c[0] = last
            c[1] = second
            c[2] = distanceCache[2]
            c[3] = distanceCache[3]
            c[4] = last - 1
            c[5] = last + 1
            c[6] = last - 2
            c[7] = last + 2
            c[8] = last - 3
            c[9] = last + 3
            c[10] = second - 1
            c[11] = second + 1
            c[12] = second - 2
            c[13] = second + 2
            c[14] = second - 3
            c[15] = second + 3
        }

        /** Updates the distance cache after a copy at [distance], as the decoder will. */
        private fun pushDistance(distance: Int) {
            val c = distanceCache
            if (distance != c[0]) {
                c[3] = c[2]
                c[2] = c[1]
                c[1] = c[0]
                c[0] = distance
                prepareCandidates()
            }
        }

        /**
         * Finds the match at [p] of at most [maxLength] bytes with the best score above [minScore], among the distances
         * of the cache then in the hash chain, setting [bestLength], [bestDistance] and [bestScore]; inserts [p] in its
         * chain.
         */
        private fun findLongestMatch(p: Int, maxLength: Int, minScore: Int) {
            val b = input
            val maxDistance = minOf(p - start, maxSearch)
            var bestLength = 0
            var bestDistance = 0
            var bestScore = minScore
            val candidates = candidates
            for (i in 0 until cacheCandidates) {
                val distance = candidates[i]
                if (distance <= 0 || distance > maxDistance) continue
                // The length needed to beat the best score
                var needed = (bestScore - LAST_DISTANCE_SCORE) / LITERAL_SCORE + 1
                if (needed < 2) needed = 2
                if (needed > maxLength) break
                val q = p - distance
                if (b[q + needed - 1] != b[p + needed - 1]) continue
                val length = matchLength(q, p, maxLength)
                if (length >= 3 || (length == 2 && i < 2)) {
                    var score = LAST_DISTANCE_SCORE + LITERAL_SCORE * length
                    if (score > bestScore) {
                        if (i != 0) score -= 39 + ((0x1CA10 ushr (i and 0xE)) and 0xE)
                        if (score > bestScore) {
                            bestScore = score
                            bestLength = length
                            bestDistance = distance
                            if (length == maxLength) break
                        }
                    }
                }
            }
            if (p + MIN_MATCH <= end) {
                val h = hash(p)
                var candidate = head[h]
                head[h] = p
                prev[p and windowMask] = candidate
                if (bestLength < maxLength) {
                    val lowest = p - maxDistance
                    var chain = maxChain
                    val prev = prev
                    val windowMask = windowMask
                    while (candidate >= lowest) {
                        // The length needed to beat the best score at this distance: it only grows along the chain
                        val distance = p - candidate
                        var needed = (bestScore - SCORE_BASE + DISTANCE_PENALTY * log2Floor(distance)) / LITERAL_SCORE + 1
                        if (needed < MIN_MATCH) needed = MIN_MATCH
                        if (needed > maxLength) break
                        if (b[candidate + needed - 1] == b[p + needed - 1]) {
                            val length = matchLength(candidate, p, maxLength)
                            if (length >= needed) {
                                bestScore = SCORE_BASE + LITERAL_SCORE * length - DISTANCE_PENALTY * log2Floor(distance)
                                bestLength = length
                                bestDistance = distance
                                if (length >= niceLength || length == maxLength) break
                            }
                        }
                        if (--chain == 0) break
                        candidate = prev[candidate and windowMask]
                    }
                }
            }
            this.bestLength = bestLength
            this.bestDistance = bestDistance
            this.bestScore = bestScore
        }

        /**
         * Parses input[from, to) into commands, greedily up to quality 3, lazily above (brotli's parse with its hash
         * chains in place of its buckets).
         */
        private fun parseGreedy(from: Int, to: Int) {
            val randomWindow = if (quality < 9) 64 else 512
            var p = from
            var insertStart = from
            // The positions up to which the hash chains hold all the positions, and after which matches are only looked
            // for every 2 or 4 positions (data which does not compress)
            var inserted = from - 1
            var skipAfter = p + randomWindow
            while (to - p >= MIN_MATCH) {
                findLongestMatch(p, to - p, MIN_SCORE)
                inserted = p
                if (bestScore > MIN_SCORE) {
                    if (lazyMatching) {
                        var delayed = 0
                        while (to - p - 1 >= MIN_MATCH) {
                            val length = bestLength
                            val distance = bestDistance
                            val score = bestScore
                            findLongestMatch(p + 1, to - p - 1, score + LAZY_COST - 1)
                            inserted = p + 1
                            if (bestLength > 0) {
                                p++
                                if (++delayed < 4) continue
                                break
                            }
                            bestLength = length
                            bestDistance = distance
                            bestScore = score
                            break
                        }
                    }
                    val length = bestLength
                    val distance = bestDistance
                    addCommand(p - insertStart, length, distance)
                    pushDistance(distance)
                    // The positions of the copy are inserted in the hash chains, only the last ones of a long repetition
                    var rangeStart = maxOf(p + 1, inserted + 1)
                    val rangeEnd = minOf(p + length, end - MIN_MATCH + 1)
                    if (distance < (length ushr 2)) rangeStart = minOf(rangeEnd, maxOf(rangeStart, p + length - (distance shl 2)))
                    if (quality < 4 && rangeEnd - rangeStart > 16) {
                        for (q in rangeStart until rangeStart + 8) insert(q)
                        rangeStart = rangeEnd - 8
                    }
                    for (q in rangeStart until rangeEnd) insert(q)
                    p += length
                    insertStart = p
                    skipAfter = p + 2 * length + randomWindow
                } else {
                    p++
                    if (p > skipAfter) {
                        // No match for long: the data does not compress, positions are skipped
                        if (p > skipAfter + 4 * randomWindow) {
                            val jump = minOf(p + 16, to - MIN_MATCH)
                            while (p < jump) {
                                insert(p)
                                p += 4
                            }
                        } else {
                            val jump = minOf(p + 8, to - MIN_MATCH)
                            while (p < jump) {
                                insert(p)
                                p += 2
                            }
                        }
                    }
                }
            }
            if (insertStart < to) addCommand(to - insertStart, 0, 0)
        }

        private fun addCommand(insert: Int, copy: Int, distance: Int) {
            if (commandCount == commandInserts.size) {
                val size = commandCount * 2
                commandInserts = commandInserts.copyOf(size)
                commandCopies = commandCopies.copyOf(size)
                commandDistances = commandDistances.copyOf(size)
            }
            commandInserts[commandCount] = insert
            commandCopies[commandCount] = copy
            commandDistances[commandCount] = distance
            commandCount++
        }

        // ---- Optimal parse with binary trees (qualities 10 and 11)

        /**
         * Parses input[from, to) into commands by windows: the matches of each position are found, a greedy parse of
         * them gives the costs of the codes, and the cheapest commands for these costs are found (twice at quality 11,
         * the second time with the costs of the first).
         */
        private fun parseOptimal(from: Int, to: Int) {
            var p = from
            var pending = 0
            val cache = savedCache
            while (p < to) {
                val windowEnd = if (to - p > OPTIMAL_WINDOW) p + OPTIMAL_WINDOW else to
                val last = windowEnd == to
                findAllMatches(p, windowEnd, to)
                val committed = commandCount
                distanceCache.copyInto(cache)
                greedyOnMatches(p, windowEnd)
                buildCostModel(committed, commandCount, p, false)
                commandCount = committed
                var left = shortestPath(p, windowEnd, pending, last)
                if (quality >= 11) {
                    // Two more parses, with the costs of the first one's codes and with the literals costed as if all
                    // the bytes were: the one whose codes are estimated to cost the least is kept
                    var bestCost = estimateCost(committed, p - pending, left)
                    saveCandidate(committed, left)
                    for (alternative in 0 until 2) {
                        buildCostModel(committed, commandCount, p - pending, alternative == 1)
                        commandCount = committed
                        cache.copyInto(distanceCache)
                        left = shortestPath(p, windowEnd, pending, last)
                        val cost = estimateCost(committed, p - pending, left)
                        if (cost < bestCost) {
                            bestCost = cost
                            saveCandidate(committed, left)
                        }
                    }
                    left = restoreCandidate(committed)
                }
                pending = left
                p = windowEnd
            }
        }

        /** Saves the commands from [from] and the distance cache after them as the best parse, with [left] literals. */
        private fun saveCandidate(from: Int, left: Int) {
            val n = commandCount - from
            if (candidateInserts.size < n) {
                candidateInserts = IntArray(n + n / 2)
                candidateCopies = IntArray(n + n / 2)
                candidateDistances = IntArray(n + n / 2)
            }
            commandInserts.copyInto(candidateInserts, 0, from, from + n)
            commandCopies.copyInto(candidateCopies, 0, from, from + n)
            commandDistances.copyInto(candidateDistances, 0, from, from + n)
            candidateCount = n
            candidateLeft = left
            distanceCache.copyInto(candidateCache)
        }

        /** Restores the best parse from [from], returning its literals left. */
        private fun restoreCandidate(from: Int): Int {
            commandCount = from
            for (i in 0 until candidateCount) addCommand(candidateInserts[i], candidateCopies[i], candidateDistances[i])
            candidateCache.copyInto(distanceCache)
            return candidateLeft
        }

        /**
         * The estimated size in bits of the commands from [from] to the last one, which produce the input from [begin],
         * followed by [left] literals.
         */
        private fun estimateCost(from: Int, begin: Int, left: Int): Double {
            val to = commandCount
            if (left > 0) addCommand(left, 0, 0)
            val end = commandCount
            prepareCommands(from, end)
            chooseDistanceParameters(from, end)
            assignDistanceSymbols(from, end)
            chooseLiteralContexts(from, end, begin)
            var cost = literalCostEstimate
            val commands = commandHistogram
            commands.fill(0)
            val distances = distanceHistograms
            distances.fill(0, 0, distanceAlphabet)
            var extra = 0
            for (c in from until end) {
                commands[commandSymbols[c]]++
                val insertCode = insertLengthCode(commandInserts[c])
                extra += INSERT_EXTRA[insertCode]
                val copy = commandCopies[c]
                if (copy > 0) extra += COPY_EXTRA[copyLengthCode(copy)]
                val symbol = commandDistanceSymbols[c]
                if (symbol >= 0) {
                    distances[symbol]++
                    extra += distanceExtraBits[symbol]
                }
            }
            cost += populationCost(commands, 0, COMMANDS, commands, -1, costScratch)
            cost += populationCost(distances, 0, distanceAlphabet, distances, -1, costScratch) + extra
            commandCount = to
            return cost
        }

        /**
         * Finds the matches of the positions of input[from, to), copies within input[from, segmentEnd), into
         * [matchData]; a copy longer than [maxOptimalLength] is kept alone, and the positions it covers are skipped.
         */
        private fun findAllMatches(from: Int, to: Int, segmentEnd: Int) {
            val n = to - from
            if (matchStarts.size < n) {
                matchStarts = IntArray(n)
                matchCounts = IntArray(n)
            }
            if (matchData.isEmpty()) matchData = IntArray(4 * n + 1024)
            var count = 0
            var i = 0
            while (i < n) {
                val p = from + i
                matchStarts[i] = count
                matchCounts[i] = 0
                val maxLength = segmentEnd - p
                if (maxLength < MIN_MATCH || p + MIN_MATCH > end) {
                    i++
                    continue
                }
                if (count + 2 * MAX_TREE_DEPTH + 512 > matchData.size) matchData = matchData.copyOf(matchData.size * 2)
                val found = findMatchesAt(p, maxLength, count)
                if (found > 0 && matchData[count + found - 2] > maxOptimalLength) {
                    val length = matchData[count + found - 2]
                    matchData[count] = length
                    matchData[count + 1] = matchData[count + found - 1]
                    matchCounts[i] = 2
                    count += 2
                    val skipEnd = minOf(n, i + length)
                    storeRange(p + 1, from + skipEnd, segmentEnd)
                    for (k in i + 1 until skipEnd) {
                        matchStarts[k] = count
                        matchCounts[k] = -1
                    }
                    i = skipEnd
                    continue
                }
                matchCounts[i] = found
                count += found
                i++
            }
        }

        /**
         * Finds the matches at [p] of at most [maxLength] bytes, one for each length (the closest found), as pairs of
         * length and distance at matchData[offset...]: the short ones among the last positions, then the others in the
         * binary tree of the hash, where [p] is inserted (brotli's H10). Returns the number of ints stored.
         */
        private fun findMatchesAt(p: Int, maxLength: Int, offset: Int): Int {
            val b = input
            val data = matchData
            val maxDistance = minOf(p - start, maxBackward)
            var n = offset
            var best = 1
            val stop = maxOf(p - (if (quality >= 11) 64 else 16), p - maxDistance - 1)
            var q = p - 1
            while (q > stop && best <= 2) {
                if (b[q] == b[p] && b[q + 1] == b[p + 1]) {
                    val length = matchLength(q, p, maxLength)
                    if (length > best) {
                        best = length
                        data[n++] = length
                        data[n++] = p - q
                    }
                }
                q--
            }
            if (best < maxLength) n = searchTree(p, maxLength, maxDistance, best, n, true)
            return n - offset
        }

        /** Inserts the positions of [from, to) in the binary trees, only some of them for a long range. */
        private fun storeRange(from: Int, to: Int, segmentEnd: Int) {
            var i = from
            var j = from
            if (from + 63 <= to) i = to - 63
            if (from + 512 <= i) {
                while (j < i) {
                    storePosition(j, segmentEnd)
                    j += 8
                }
            }
            while (i < to) {
                storePosition(i, segmentEnd)
                i++
            }
        }

        private fun storePosition(p: Int, segmentEnd: Int) {
            if (segmentEnd - p >= MAX_TREE_COMPARE && p + MIN_MATCH <= end) {
                searchTree(p, MAX_TREE_COMPARE, minOf(p - start, maxBackward), Int.MAX_VALUE, 0, false)
            }
        }

        /**
         * Searches the binary tree of the hash of [p] for the matches longer than [bestLength], stored from
         * matchData[offset] if [record], returning the new end; inserts [p] as the new root of the tree when at least
         * [MAX_TREE_COMPARE] bytes can be compared.
         */
        private fun searchTree(p: Int, maxLength: Int, maxDistance: Int, bestLength: Int, offset: Int, record: Boolean): Int {
            val b = input
            val forest = forest
            val mask = windowMask
            val data = matchData
            val maxCompare = if (maxLength < MAX_TREE_COMPARE) maxLength else MAX_TREE_COMPARE
            val reroot = maxLength >= MAX_TREE_COMPARE
            val key = hash(p)
            var candidate = buckets[key]
            // The slots of the rightmost node of the left subtree and of the leftmost node of the right subtree of p,
            // and the lengths matched by these subtrees
            var nodeLeft = 2 * (p and mask)
            var nodeRight = nodeLeft + 1
            var bestLeft = 0
            var bestRight = 0
            var best = bestLength
            var n = offset
            if (reroot) buckets[key] = p
            var depth = MAX_TREE_DEPTH
            while (true) {
                if (candidate < 0 || p - candidate > maxDistance || depth-- == 0) {
                    if (reroot) {
                        forest[nodeLeft] = -1
                        forest[nodeRight] = -1
                    }
                    break
                }
                val common = if (bestLeft < bestRight) bestLeft else bestRight
                val length = common + matchLength(candidate + common, p + common, maxLength - common)
                if (record && length > best) {
                    best = length
                    data[n++] = length
                    data[n++] = p - candidate
                }
                val slot = 2 * (candidate and mask)
                if (length >= maxCompare) {
                    if (reroot) {
                        forest[nodeLeft] = forest[slot]
                        forest[nodeRight] = forest[slot + 1]
                    }
                    break
                }
                if ((b[p + length].toInt() and 0xFF) > (b[candidate + length].toInt() and 0xFF)) {
                    bestLeft = length
                    if (reroot) forest[nodeLeft] = candidate
                    nodeLeft = slot + 1
                    candidate = forest[nodeLeft]
                } else {
                    bestRight = length
                    if (reroot) forest[nodeRight] = candidate
                    nodeRight = slot
                    candidate = forest[nodeRight]
                }
            }
            return n
        }

        /**
         * Parses input[from, to) greedily with the matches found and the distance cache, as [parseGreedy] does, for
         * the statistics of its commands.
         */
        private fun greedyOnMatches(from: Int, to: Int) {
            val c = distanceCache
            var c0 = c[0]
            var c1 = c[1]
            var c2 = c[2]
            var c3 = c[3]
            var p = from
            var insertStart = from
            while (p < to) {
                val i = p - from
                val count = matchCounts[i]
                val maxLength = to - p
                var bestLength = 0
                var bestDistance = 0
                var bestScore = MIN_SCORE
                if (count >= 0 && maxLength >= 2) {
                    val maxDistance = minOf(p - start, maxBackward)
                    for (code in 0 until 4) {
                        val distance = when (code) {
                            0 -> c0
                            1 -> c1
                            2 -> c2
                            else -> c3
                        }
                        if (distance > maxDistance) continue
                        val length = matchLength(p - distance, p, maxLength)
                        if (length >= 3 || (length == 2 && code < 2)) {
                            val score = LAST_DISTANCE_SCORE + LITERAL_SCORE * length - (if (code == 0) 0 else 39 + code)
                            if (score > bestScore) {
                                bestScore = score
                                bestLength = length
                                bestDistance = distance
                            }
                        }
                    }
                    val first = matchStarts[i]
                    for (m in first until first + count step 2) {
                        val length = minOf(matchData[m], maxLength)
                        if (length < MIN_MATCH) continue
                        val distance = matchData[m + 1]
                        val score = SCORE_BASE + LITERAL_SCORE * length - DISTANCE_PENALTY * log2Floor(distance)
                        if (score > bestScore) {
                            bestScore = score
                            bestLength = length
                            bestDistance = distance
                        }
                    }
                }
                if (bestLength > 0) {
                    addCommand(p - insertStart, bestLength, bestDistance)
                    if (bestDistance != c0) {
                        c3 = c2
                        c2 = c1
                        c1 = c0
                        c0 = bestDistance
                    }
                    p += bestLength
                    insertStart = p
                } else {
                    p++
                }
            }
            if (insertStart < to) addCommand(to - insertStart, 0, 0)
        }

        /**
         * Sets the cost model from the commands [from, to), which produce the input from [begin]: the costs of the
         * symbols of their codes, the literals by context as they would be coded (or as all the bytes if [allBytes]).
         */
        private fun buildCostModel(from: Int, to: Int, begin: Int, allBytes: Boolean) {
            prepareCommands(from, to)
            chooseDistanceParameters(from, to)
            assignDistanceSymbols(from, to)
            if (allBytes) {
                // The literals as if all the bytes were
                var bytes = 0
                for (c in from until to) bytes += commandInserts[c] + commandCopies[c]
                addCommand(bytes, 0, 0)
                commandCount--
                chooseLiteralContexts(to, to + 1, begin)
            } else {
                chooseLiteralContexts(from, to, begin)
            }
            val commands = commandHistogram
            commands.fill(0)
            val distances = distanceHistograms
            distances.fill(0, 0, distanceAlphabet)
            for (c in from until to) {
                commands[commandSymbols[c]]++
                val symbol = commandDistanceSymbols[c]
                if (symbol >= 0) distances[symbol]++
            }
            setCosts(commands, 0, COMMANDS, commandCosts, false)
            setCosts(distances, 0, distanceAlphabet, distanceCosts, false)
            // The short codes are always possible: they cost at most as much as an explicit distance
            for (t in 0 until literalTrees) setCosts(literalHistograms, t * LITERALS, LITERALS, literalCosts, true)
        }

        /**
         * Sets costs[offset, offset + size) to the bits (in 1/16) of the symbols of histogram[offset...]: the entropy of
         * each, at least one bit, and for a missing symbol two bits more than for one seen once (brotli's).
         */
        private fun setCosts(histogram: IntArray, offset: Int, size: Int, costs: IntArray, literals: Boolean) {
            var sum = 0
            for (i in offset until offset + size) sum += histogram[i]
            var missingSum = sum
            if (!literals) for (i in offset until offset + size) if (histogram[i] == 0) missingSum++
            val log2Sum = log2(maxOf(sum, 1))
            val missing = ((log2(maxOf(missingSum, 1)) + 2) * 16 + 0.5).toInt()
            for (i in offset until offset + size) {
                val v = histogram[i]
                costs[i] = if (v == 0) missing else maxOf(16, ((log2Sum - log2(v)) * 16 + 0.5).toInt())
            }
        }

        /** The cost (in 1/16 bits) of an explicit [distance] with the distance parameters set. */
        private fun explicitDistanceCost(distance: Int): Int {
            val direct = directCodes
            if (distance <= direct) return distanceCosts[15 + distance]
            val postfix = postfixBits
            val d = (1 shl (postfix + 2)) + (distance - 1 - direct)
            val bucket = log2Floor(d) - 1
            val prefix = (d ushr bucket) and 1
            val bits = bucket - postfix
            return distanceCosts[16 + direct + ((2 * (bits - 1) + prefix) shl postfix) + (d and ((1 shl postfix) - 1))] + (bits shl 4)
        }

        /** Adds the start node [node] with [key] (its cost less that of its literals) to the queue of the best ones. */
        private fun queuePush(node: Int, key: Int) {
            val nodes = queueNodes
            val keys = queueKeys
            var i: Int
            if (queueSize < startCandidates) {
                i = queueSize++
            } else {
                // Full: replaces the worst, unless worse
                i = startCandidates - 1
                if (keys[i] <= key) return
            }
            while (i > 0 && keys[i - 1] > key) {
                nodes[i] = nodes[i - 1]
                keys[i] = keys[i - 1]
                i--
            }
            nodes[i] = node
            keys[i] = key
        }

        /**
         * Adds the cheapest commands for input[from, to) with the cost model, after [pending] literals before [from]
         * that the first command inserts. Returns the literals left at the end, inserted by the next window, or 0 if
         * [last] (they are then inserted by a last command).
         */
        private fun shortestPath(from: Int, to: Int, pending: Int, last: Boolean): Int {
            val n = to - from
            if (nodeCosts.size < n + 1) {
                nodeCosts = IntArray(n + 1)
                nodeLengths = IntArray(n + 1)
                nodeDistances = IntArray(n + 1)
                nodeStarts = IntArray(n + 1)
                nodeCaches = IntArray(4 * (n + 1))
                nodePath = IntArray(n + 1)
                literalPrefix = IntArray(n + 1)
            }
            val b = input
            val costs = nodeCosts
            val lengths = nodeLengths
            val distances = nodeDistances
            val starts = nodeStarts
            val caches = nodeCaches
            val prefix = literalPrefix
            val commandCosts = commandCosts
            val distanceCosts = distanceCosts
            // The cost of the literals up to each position, by context as they will be coded
            val lut = CONTEXT_LUT
            val lutLast = literalContextMode * 512
            val lutSecond = lutLast + 256
            val treeBase = literalTreeBase
            var p1 = if (from > start) b[from - 1].toInt() and 0xFF else 0
            var p2 = if (from > start + 1) b[from - 2].toInt() and 0xFF else 0
            var sum = 0
            prefix[0] = 0
            for (i in 0 until n) {
                val v = b[from + i].toInt() and 0xFF
                sum += literalCosts[treeBase[lut[lutLast + p1] or lut[lutSecond + p2]] or v]
                prefix[i + 1] = sum
                p2 = p1
                p1 = v
            }
            costs.fill(INFINITE, 1, n + 1)
            costs[0] = 0
            distanceCache.copyInto(caches, 0)
            queueSize = 0
            val candidates = minOf(startCandidates, queueNodes.size)
            for (i in 0..n) {
                val cost = costs[i]
                if (cost < INFINITE) {
                    if (i > 0) {
                        // The distance cache after the copy ending here
                        val s = 4 * starts[i]
                        val t = 4 * i
                        val d = distances[i]
                        if (d == caches[s]) {
                            caches[t] = caches[s]
                            caches[t + 1] = caches[s + 1]
                            caches[t + 2] = caches[s + 2]
                            caches[t + 3] = caches[s + 3]
                        } else {
                            caches[t] = d
                            caches[t + 1] = caches[s]
                            caches[t + 2] = caches[s + 1]
                            caches[t + 3] = caches[s + 2]
                        }
                    }
                    queuePush(i, cost - prefix[i])
                }
                if (i == n) break
                val count = matchCounts[i]
                if (count < 0) continue
                val maxLength = n - i
                if (maxLength < 2) continue
                // The copies at the distances of the cache are not longer, so that the work by position is bounded
                // (the long copies are among the matches found)
                val maxCacheLength = if (maxLength < maxOptimalLength) maxLength else maxOptimalLength
                val p = from + i
                val maxDistance = minOf(p - start, maxBackward)
                val literalsHere = prefix[i]
                for (k in 0 until minOf(candidates, queueSize)) {
                    val j = queueNodes[k]
                    val insert = i - j + (if (j == 0) pending else 0)
                    val insertCode = insertLengthCode(insert)
                    val base = costs[j] + literalsHere - prefix[j] + (INSERT_EXTRA[insertCode] shl 4)
                    // The distances of the cache, from the cheapest codes
                    val cb = 4 * j
                    val c0 = caches[cb]
                    val c1 = caches[cb + 1]
                    var bestLength = 1
                    for (code in 0 until 16) {
                        val distance = when {
                            code < 4 -> caches[cb + code]
                            code < 10 -> c0 + SHORT_CODE_OFFSETS[code]
                            else -> c1 + SHORT_CODE_OFFSETS[code]
                        }
                        if (distance <= 0 || distance > maxDistance) continue
                        val q = p - distance
                        if (b[q + bestLength] != b[p + bestLength]) continue
                        val length = matchLength(q, p, maxCacheLength)
                        if (length <= bestLength) continue
                        val distanceCost = base + distanceCosts[code]
                        for (l in bestLength + 1..length) {
                            val copyCode = copyLengthCode(l)
                            val implicit = code == 0 && insertCode < 8 && copyCode < 16
                            val c = (if (implicit) base else distanceCost) + (COPY_EXTRA[copyCode] shl 4) +
                                commandCosts[commandSymbol(insertCode, copyCode, implicit)]
                            if (c < costs[i + l]) {
                                costs[i + l] = c
                                lengths[i + l] = l
                                distances[i + l] = distance
                                starts[i + l] = j
                            }
                        }
                        bestLength = length
                        if (bestLength == maxCacheLength) break
                    }
                    // The matches found, from the two best start positions
                    if (k >= 2 || count == 0) continue
                    var len = bestLength + 1
                    val first = matchStarts[i]
                    for (m in first until first + count step 2) {
                        val matchLength = if (matchData[m] < maxLength) matchData[m] else maxLength
                        if (matchLength < len) continue
                        val distance = matchData[m + 1]
                        val distanceCost = base + explicitDistanceCost(distance)
                        if (len < matchLength && matchLength > maxOptimalLength) len = matchLength
                        while (len <= matchLength) {
                            val copyCode = copyLengthCode(len)
                            val c = distanceCost + (COPY_EXTRA[copyCode] shl 4) + commandCosts[commandSymbol(insertCode, copyCode, false)]
                            if (c < costs[i + len]) {
                                costs[i + len] = c
                                lengths[i + len] = len
                                distances[i + len] = distance
                                starts[i + len] = j
                            }
                            len++
                        }
                    }
                }
            }
            // The best end: a start position followed by literals to the end
            val endNode = queueNodes[0]
            // The commands, from the end back
            var path = 0
            val pathNodes = nodePath
            var x = endNode
            while (x > 0) {
                pathNodes[path++] = x
                x = starts[x]
            }
            var previous = 0
            for (k in path - 1 downTo 0) {
                val node = pathNodes[k]
                val length = lengths[node]
                addCommand(node - length - previous + (if (previous == 0) pending else 0), length, distances[node])
                previous = node
            }
            caches.copyInto(distanceCache, 0, 4 * endNode, 4 * endNode + 4)
            val left = n - endNode + (if (endNode == 0) pending else 0)
            if (last) {
                if (left > 0) addCommand(left, 0, 0)
                return 0
            }
            return left
        }

        // ---- Meta-blocks

        /**
         * Writes the commands parsed for input[begin, finish) as meta-blocks: from quality 4, split in chunks of commands
         * where separate codes are estimated to cost less. Returns true if the last meta-block is stored.
         */
        private fun writeSegment(begin: Int, finish: Int, last: Boolean): Boolean {
            val n = commandCount
            val chunkSize = maxOf(MIN_CHUNK, (finish - begin) / MAX_CHUNKS + 1)
            if (quality < 4 || finish - begin < 2 * chunkSize) return writeMetaBlock(0, n, begin, finish, last)
            // The commands in chunks of about chunkSize bytes, and the histograms of their symbols, the distances
            // without postfix bits or direct codes
            prepareCommands(0, n)
            setDistanceParameters(0, 0)
            assignDistanceSymbols(0, n)
            if (chunkHistograms.isEmpty()) chunkHistograms = IntArray(MAX_CHUNKS * CHUNK_ALPHABET)
            val h = chunkHistograms
            var chunks = 0
            var c = 0
            var pos = begin
            chunkCommands[0] = 0
            chunkPositions[0] = begin
            while (c < n) {
                val base = chunks * CHUNK_ALPHABET
                h.fill(0, base, base + CHUNK_ALPHABET)
                val chunkEnd = if (chunks == MAX_CHUNKS - 1) finish else pos + chunkSize
                while (c < n && pos < chunkEnd) {
                    val insert = commandInserts[c]
                    for (k in pos until pos + insert) h[base + (input[k].toInt() and 0xFF)]++
                    h[base + LITERALS + commandSymbols[c]]++
                    val symbol = commandDistanceSymbols[c]
                    if (symbol >= 0) h[base + LITERALS + COMMANDS + symbol]++
                    pos += insert + commandCopies[c]
                    c++
                }
                chunks++
                chunkCommands[chunks] = c
                chunkPositions[chunks] = pos
            }
            splitCount = 0
            split(0, chunks)
            var stored = false
            var from = 0
            for (i in 0..splitCount) {
                val to = if (i < splitCount) splits[i] else chunks
                stored = writeMetaBlock(chunkCommands[from], chunkCommands[to], chunkPositions[from], chunkPositions[to], last && to == chunks)
                from = to
            }
            return stored
        }

        /**
         * Adds to [splits] where the chunks [from, to) are split: at the chunk where the two parts cost the least, if
         * less than the whole and a meta-block header, then each part likewise.
         */
        private fun split(from: Int, to: Int) {
            if (to - from < 2) return
            val h = chunkHistograms
            val whole = rangeHistogram
            whole.fill(0)
            for (k in from until to) {
                val base = k * CHUNK_ALPHABET
                for (s in 0 until CHUNK_ALPHABET) whole[s] += h[base + s]
            }
            val wholeCost = chunkCost(whole, whole, false)
            val left = leftHistogram
            left.fill(0)
            var bestCost = Double.MAX_VALUE
            var best = -1
            for (k in from + 1 until to) {
                val base = (k - 1) * CHUNK_ALPHABET
                for (s in 0 until CHUNK_ALPHABET) left[s] += h[base + s]
                val cost = chunkCost(left, left, false) + chunkCost(whole, left, true)
                if (cost < bestCost) {
                    bestCost = cost
                    best = k
                }
            }
            if (bestCost + META_BLOCK_COST >= wholeCost) return
            split(from, best)
            splits[splitCount++] = best
            split(best, to)
        }

        /** The estimated cost of the symbols of a chunk histogram, [histogram] less [minus] if [subtract]. */
        private fun chunkCost(histogram: IntArray, minus: IntArray, subtract: Boolean): Double {
            val v = if (subtract) {
                val d = differenceHistogram
                for (s in 0 until CHUNK_ALPHABET) d[s] = histogram[s] - minus[s]
                d
            } else {
                histogram
            }
            return populationCost(v, 0, LITERALS, v, -1, costScratch) +
                populationCost(v, LITERALS, COMMANDS, v, -1, costScratch) +
                populationCost(v, LITERALS + COMMANDS, 64, v, -1, costScratch)
        }

        /**
         * Writes the commands [from, to), which produce input[begin, finish), as a meta-block, or stores the bytes if
         * that is smaller, returning true then.
         */
        private fun writeMetaBlock(from: Int, to: Int, begin: Int, finish: Int, last: Boolean): Boolean {
            val savedSize = outSize
            val savedBuffer = bitBuffer
            val savedCount = bitCount
            prepareCommands(from, to)
            chooseDistanceParameters(from, to)
            assignDistanceSymbols(from, to)
            chooseLiteralContexts(from, to, begin)
            chooseDistanceContexts(from, to)
            commandHistogram.fill(0)
            for (c in from until to) commandHistogram[commandSymbols[c]]++

            ensureCapacity(2 * (finish - begin) + 16 * (to - from) + 1024 * (literalTrees + distanceTrees + 4))
            writeMetaBlockHeader(finish - begin, last, false)
            // A single block type of each category
            putBits(0, 3)
            putBits(postfixBits, 2)
            putBits(directCodes ushr postfixBits, 4)
            putBits(literalContextMode, 2)
            storeContextMap(literalContextMap, LITERAL_CONTEXTS, literalTrees)
            storeContextMap(distanceContextMap, DISTANCE_CONTEXTS, distanceTrees)
            for (t in 0 until literalTrees) {
                buildAndStoreCode(literalHistograms, t * LITERALS, LITERALS, literalLengths, literalCodes)
            }
            buildAndStoreCode(commandHistogram, 0, COMMANDS, commandLengths, commandCodes)
            for (t in 0 until distanceTrees) {
                buildAndStoreCode(distanceHistograms, t * distanceAlphabet, distanceAlphabet, distanceLengths, distanceCodes)
            }
            writeCommands(from, to, begin)

            // Stored if smaller: the header, the bytes from the next byte boundary, and the empty last meta-block after
            val startBit = savedSize * 8 + savedCount
            val headerBits = 4 + 4 * nibbles(finish - begin)
            val storedEnd = ((startBit + headerBits + 7) and 7.inv()) + 8 * (finish - begin) + (if (last) 2 else 0)
            if (outSize * 8 + bitCount > storedEnd) {
                outSize = savedSize
                bitBuffer = savedBuffer
                bitCount = savedCount
                writeStored(begin, finish)
                return true
            }
            metaBlockCache.copyInto(streamCache)
            return false
        }

        private fun nibbles(length: Int): Int = if (length - 1 < (1 shl 16)) 4 else if (length - 1 < (1 shl 20)) 5 else 6

        private fun writeMetaBlockHeader(length: Int, last: Boolean, stored: Boolean) {
            putBits(if (last) 1 else 0, 1)
            if (last) putBits(0, 1) // ISLASTEMPTY
            val nibbles = nibbles(length)
            putBits(nibbles - 4, 2)
            putBits(length - 1, nibbles * 4)
            if (!last) putBits(if (stored) 1 else 0, 1)
        }

        private fun writeStored(begin: Int, finish: Int) {
            writeMetaBlockHeader(finish - begin, false, true)
            alignToByte()
            ensureCapacity(finish - begin)
            input.copyInto(out, outSize, begin, finish)
            outSize += finish - begin
        }

        private fun writeWindowBits() {
            when {
                windowBits == 16 -> putBits(0, 1)
                windowBits == 17 -> putBits(1, 7)
                windowBits > 17 -> putBits(((windowBits - 17) shl 1) or 1, 4)
                else -> putBits(((windowBits - 8) shl 4) or 1, 7)
            }
        }

        /**
         * Computes the insert-and-copy symbol of the commands [from, to) and their short distance codes, with the
         * distance cache of the decoder, leaving its state after them in [metaBlockCache].
         */
        private fun prepareCommands(from: Int, to: Int) {
            if (commandSymbols.size < to) {
                val size = maxOf(to, commandInserts.size)
                commandSymbols = IntArray(size)
                commandShortCodes = IntArray(size)
                commandDistanceSymbols = IntArray(size)
                commandDistanceExtras = IntArray(size)
            }
            var c0 = streamCache[0]
            var c1 = streamCache[1]
            var c2 = streamCache[2]
            var c3 = streamCache[3]
            for (c in from until to) {
                val insertCode = insertLengthCode(commandInserts[c])
                val copy = commandCopies[c]
                if (copy == 0) {
                    // The copy is not executed: any copy code without extra bits
                    commandSymbols[c] = commandSymbol(insertCode, 2, insertCode < 8)
                    commandShortCodes[c] = NO_DISTANCE
                    continue
                }
                val copyCode = copyLengthCode(copy)
                val distance = commandDistances[c]
                val code = shortCode(distance, c0, c1, c2, c3)
                if (code != 0) {
                    c3 = c2
                    c2 = c1
                    c1 = c0
                    c0 = distance
                }
                commandShortCodes[c] = code
                commandSymbols[c] = commandSymbol(insertCode, copyCode, code == 0 && insertCode < 8 && copyCode < 16)
            }
            metaBlockCache[0] = c0
            metaBlockCache[1] = c1
            metaBlockCache[2] = c2
            metaBlockCache[3] = c3
        }

        /** Sets the postfix bits and the direct codes of the distances, those with the smallest estimated cost from quality 5. */
        private fun chooseDistanceParameters(from: Int, to: Int) {
            setDistanceParameters(0, 0)
            if (quality < 5) return
            var explicit = 0
            for (c in from until to) if (commandShortCodes[c] == EXPLICIT_DISTANCE) explicit++
            if (explicit < 16) return
            var bestCost = distanceCost(from, to, 0, 0)
            var bestPostfix = 0
            var bestDirect = 0
            val maxMsb = if (quality >= 9) 15 else 0
            for (postfix in 0..3) {
                var previous = Double.MAX_VALUE
                for (msb in 0..maxMsb) {
                    if (postfix == 0 && msb == 0) continue
                    val cost = distanceCost(from, to, postfix, msb shl postfix)
                    if (cost < bestCost) {
                        bestCost = cost
                        bestPostfix = postfix
                        bestDirect = msb shl postfix
                    }
                    if (cost > previous) break
                    previous = cost
                }
            }
            setDistanceParameters(bestPostfix, bestDirect)
        }

        private fun setDistanceParameters(postfix: Int, direct: Int) {
            postfixBits = postfix
            directCodes = direct
            distanceAlphabet = 16 + direct + (48 shl postfix)
            for (s in 0 until distanceAlphabet) {
                distanceExtraBits[s] = if (s < 16 + direct) 0 else 1 + ((s - direct - 16) ushr (postfix + 1))
            }
        }

        /** The estimated size of the distances of the commands [from, to) with [postfix] bits and [direct] codes. */
        private fun distanceCost(from: Int, to: Int, postfix: Int, direct: Int): Double {
            val histogram = distanceHistograms
            val alphabet = 16 + direct + (48 shl postfix)
            histogram.fill(0, 0, alphabet)
            var extra = 0
            for (c in from until to) {
                val code = commandShortCodes[c]
                if (code == EXPLICIT_DISTANCE) {
                    val distance = commandDistances[c]
                    if (distance <= direct) {
                        histogram[15 + distance]++
                    } else {
                        val d = (1 shl (postfix + 2)) + (distance - 1 - direct)
                        val bucket = log2Floor(d) - 1
                        val prefix = (d ushr bucket) and 1
                        val bits = bucket - postfix
                        histogram[16 + direct + ((2 * (bits - 1) + prefix) shl postfix) + (d and ((1 shl postfix) - 1))]++
                        extra += bits
                    }
                } else if (code > 0 || (code == 0 && commandSymbols[c] >= 128)) {
                    histogram[code]++
                }
            }
            return populationCost(histogram, 0, alphabet, histogram, -1, costScratch) + extra
        }

        /** Computes the distance symbol and extra bits of the commands [from, to) with the parameters chosen. */
        private fun assignDistanceSymbols(from: Int, to: Int) {
            val postfix = postfixBits
            val direct = directCodes
            for (c in from until to) {
                val code = commandShortCodes[c]
                if (code == NO_DISTANCE || commandSymbols[c] < 128) {
                    commandDistanceSymbols[c] = -1
                } else if (code >= 0) {
                    commandDistanceSymbols[c] = code
                    commandDistanceExtras[c] = 0
                } else {
                    val distance = commandDistances[c]
                    if (distance <= direct) {
                        commandDistanceSymbols[c] = 15 + distance
                        commandDistanceExtras[c] = 0
                    } else {
                        val d = (1 shl (postfix + 2)) + (distance - 1 - direct)
                        val bucket = log2Floor(d) - 1
                        val prefix = (d ushr bucket) and 1
                        val offset = (2 + prefix) shl bucket
                        val bits = bucket - postfix
                        commandDistanceSymbols[c] = 16 + direct + ((2 * (bits - 1) + prefix) shl postfix) + (d and ((1 shl postfix) - 1))
                        commandDistanceExtras[c] = (d - offset) ushr postfix
                    }
                }
            }
        }

        /**
         * Chooses how the literals of the commands [from, to) are coded, and computes the histogram of each code: from
         * quality 4, by context, in the mode whose contexts clustered cost the least, if that is smaller than one code.
         */
        private fun chooseLiteralContexts(from: Int, to: Int, begin: Int) {
            literalContextMode = CONTEXT_LSB6
            literalTrees = 1
            literalContextMap.fill(0)
            var literals = 0
            for (c in from until to) literals += commandInserts[c]
            if (quality < 4 || literals < 1024) {
                val histogram = literalHistograms
                histogram.fill(0, 0, LITERALS)
                var pos = begin
                for (c in from until to) {
                    val insert = commandInserts[c]
                    for (k in pos until pos + insert) histogram[input[k].toInt() and 0xFF]++
                    pos += insert + commandCopies[c]
                }
                if (optimal) literalCostEstimate = populationCost(histogram, 0, LITERALS, histogram, -1, costScratch)
            } else {
                countContexts(from, to, begin)
                val h = contextHistograms
                // One code for all
                val single = literalHistograms
                single.fill(0, 0, LITERALS)
                for (i in 0 until LITERAL_CONTEXTS * LITERALS) single[i and 0xFF] += h[i]
                val singleCost = populationCost(single, 0, LITERALS, single, -1, costScratch)
                // The contexts of each mode, clustered for the modes which seem best
                var bestMode = -1
                var bestCost = singleCost
                val unclustered = modeCosts
                for (mode in 0 until 4) {
                    var cost = 0.0
                    val base = mode * LITERAL_CONTEXTS * LITERALS
                    for (ctx in 0 until LITERAL_CONTEXTS) {
                        cost += populationCost(h, base + ctx * LITERALS, LITERALS, h, -1, costScratch)
                    }
                    unclustered[mode] = cost
                }
                for (mode in 0 until 4) {
                    // Below quality 9, only the mode whose unclustered contexts cost the least
                    if (quality < 9) {
                        var better = 0
                        for (m in 0 until 4) if (unclustered[m] < unclustered[mode] || (unclustered[m] == unclustered[mode] && m < mode)) better++
                        if (better > 0) continue
                    }
                    val clusters = cluster(h, mode * LITERAL_CONTEXTS * LITERALS, LITERAL_CONTEXTS, LITERALS, LITERAL_CONTEXTS, clusterMap)
                    val cost = clusteredCost + contextMapCost(clusterMap, LITERAL_CONTEXTS, clusters)
                    if (cost < bestCost) {
                        bestCost = cost
                        bestMode = mode
                        literalTrees = clusters
                        clusterMap.copyInto(literalContextMap)
                    }
                }
                literalCostEstimate = bestCost
                if (bestMode >= 0) {
                    literalContextMode = bestMode
                    val histograms = literalHistograms
                    histograms.fill(0, 0, literalTrees * LITERALS)
                    val base = bestMode * LITERAL_CONTEXTS * LITERALS
                    for (ctx in 0 until LITERAL_CONTEXTS) {
                        val tree = literalContextMap[ctx] * LITERALS
                        for (s in 0 until LITERALS) histograms[tree + s] += h[base + ctx * LITERALS + s]
                    }
                } else {
                    literalTrees = 1
                    literalContextMap.fill(0)
                }
            }
            for (ctx in 0 until LITERAL_CONTEXTS) literalTreeBase[ctx] = literalContextMap[ctx] * LITERALS
        }

        /** Counts the literals of the commands [from, to) by context in each of the four context modes. */
        private fun countContexts(from: Int, to: Int, begin: Int) {
            if (contextHistograms.isEmpty()) contextHistograms = IntArray(4 * LITERAL_CONTEXTS * LITERALS)
            val h = contextHistograms
            h.fill(0)
            val lut = CONTEXT_LUT
            val b = input
            var pos = begin
            var p1 = if (begin > start) b[begin - 1].toInt() and 0xFF else 0
            var p2 = if (begin > start + 1) b[begin - 2].toInt() and 0xFF else 0
            for (c in from until to) {
                val insert = commandInserts[c]
                for (k in 0 until insert) {
                    val v = b[pos++].toInt() and 0xFF
                    h[((p1 and 63) shl 8) or v]++
                    h[(1 shl 14) or ((p1 ushr 2) shl 8) or v]++
                    h[(2 shl 14) or ((lut[CONTEXT_UTF8 * 512 + p1] or lut[CONTEXT_UTF8 * 512 + 256 + p2]) shl 8) or v]++
                    h[(3 shl 14) or ((lut[CONTEXT_SIGNED * 512 + p1] or lut[CONTEXT_SIGNED * 512 + 256 + p2]) shl 8) or v]++
                    p2 = p1
                    p1 = v
                }
                val copy = commandCopies[c]
                if (copy > 0) {
                    pos += copy
                    p1 = b[pos - 1].toInt() and 0xFF
                    p2 = b[pos - 2].toInt() and 0xFF
                }
            }
        }

        /**
         * Computes the histograms of the distances of the commands [from, to) and, from quality 6, clusters the four
         * contexts of the copy lengths.
         */
        private fun chooseDistanceContexts(from: Int, to: Int) {
            val alphabet = distanceAlphabet
            distanceTrees = 1
            distanceContextMap.fill(0)
            if (quality < 6) {
                val histogram = distanceHistograms
                histogram.fill(0, 0, alphabet)
                for (c in from until to) {
                    val symbol = commandDistanceSymbols[c]
                    if (symbol >= 0) histogram[symbol]++
                }
                return
            }
            val h = distanceContextHistograms
            h.fill(0, 0, DISTANCE_CONTEXTS * alphabet)
            for (c in from until to) {
                val symbol = commandDistanceSymbols[c]
                if (symbol >= 0) {
                    val copy = commandCopies[c]
                    h[(if (copy > 4) 3 else copy - 2) * alphabet + symbol]++
                }
            }
            val clusters = cluster(h, 0, DISTANCE_CONTEXTS, alphabet, DISTANCE_CONTEXTS, clusterMap)
            val histograms = distanceHistograms
            histograms.fill(0, 0, clusters * alphabet)
            for (ctx in 0 until DISTANCE_CONTEXTS) {
                val tree = clusterMap[ctx]
                for (s in 0 until alphabet) histograms[tree * alphabet + s] += h[ctx * alphabet + s]
            }
            distanceTrees = clusters
            clusterMap.copyInto(distanceContextMap, 0, 0, DISTANCE_CONTEXTS)
        }

        /**
         * Clusters the [count] histograms of [alphabet] symbols at histograms[offset...] into at most [maxClusters],
         * merging the pair that costs the least to merge while that saves bits, then moving each histogram to the cluster
         * where it costs the least. Sets [map] to the cluster of each histogram, numbered in order of appearance, and
         * [clusteredCost] to the estimated cost of the clusters; returns their number.
         */
        private fun cluster(histograms: IntArray, offset: Int, count: Int, alphabet: Int, maxClusters: Int, map: IntArray): Int {
            val work = clusterWork
            histograms.copyInto(work, 0, offset, offset + count * alphabet)
            val costs = clusterCosts
            val ids = clusterIds
            val owners = clusterOwners
            val scratch = costScratch
            var active = 0
            for (i in 0 until count) {
                owners[i] = -1
                var total = 0
                for (s in i * alphabet until (i + 1) * alphabet) total += work[s]
                if (total > 0) {
                    ids[active++] = i
                    owners[i] = i
                    costs[i] = populationCost(work, i * alphabet, alphabet, work, -1, scratch)
                }
            }
            if (active <= 1) {
                map.fill(0, 0, count)
                clusteredCost = if (active == 1) costs[ids[0]] else 12.0
                return 1
            }
            // The cost of merging each pair
            val deltas = clusterDeltas
            for (a in 0 until active) {
                val i = ids[a]
                for (b in a + 1 until active) {
                    val j = ids[b]
                    val d = populationCost(work, i * alphabet, alphabet, work, j * alphabet, scratch) - costs[i] - costs[j]
                    deltas[i * count + j] = d
                    deltas[j * count + i] = d
                }
            }
            while (active > 1) {
                var bestA = 0
                var bestB = 1
                var best = Double.MAX_VALUE
                for (a in 0 until active) {
                    val row = ids[a] * count
                    for (b in a + 1 until active) {
                        val d = deltas[row + ids[b]]
                        if (d < best) {
                            best = d
                            bestA = a
                            bestB = b
                        }
                    }
                }
                if (best >= 0.0 && active <= maxClusters) break
                val i = ids[bestA]
                val j = ids[bestB]
                for (s in 0 until alphabet) work[i * alphabet + s] += work[j * alphabet + s]
                costs[i] += costs[j] + best
                for (k in 0 until count) if (owners[k] == j) owners[k] = i
                ids[bestB] = ids[--active]
                for (a in 0 until active) {
                    val k = ids[a]
                    if (k == i) continue
                    val d = populationCost(work, i * alphabet, alphabet, work, k * alphabet, scratch) - costs[i] - costs[k]
                    deltas[i * count + k] = d
                    deltas[k * count + i] = d
                }
            }
            // Each histogram moves to the cluster where it adds the least
            if (active > 1) {
                for (i in 0 until count) {
                    if (owners[i] < 0) continue
                    var bestCluster = owners[i]
                    var best = Double.MAX_VALUE
                    for (a in 0 until active) {
                        val k = ids[a]
                        val d = populationCost(histograms, offset + i * alphabet, alphabet, work, k * alphabet, scratch) - costs[k]
                        if (d < best) {
                            best = d
                            bestCluster = k
                        }
                    }
                    owners[i] = bestCluster
                }
            }
            // Numbered in order of appearance, the empty histograms with the previous one; the clusters recomputed
            val numbers = clusterNumbers
            numbers.fill(-1, 0, count)
            var clusters = 0
            var previous = 0
            for (i in 0 until count) {
                val owner = owners[i]
                if (owner < 0) {
                    map[i] = previous
                } else {
                    if (numbers[owner] < 0) numbers[owner] = clusters++
                    map[i] = numbers[owner]
                    previous = map[i]
                }
            }
            work.fill(0, 0, clusters * alphabet)
            for (i in 0 until count) {
                if (owners[i] < 0) continue
                val target = map[i] * alphabet
                val source = offset + i * alphabet
                for (s in 0 until alphabet) work[target + s] += histograms[source + s]
            }
            var cost = 0.0
            for (k in 0 until clusters) cost += populationCost(work, k * alphabet, alphabet, work, -1, scratch)
            clusteredCost = cost
            return clusters
        }

        // ---- Context maps

        /**
         * Computes the symbols of the context map [map] of [size] entries into [mapSymbols] (a value or a run of zeros
         * after the move-to-front transform, its extra bits shl 9), setting [mapRunPrefix]; returns their number.
         */
        private fun contextMapSymbols(map: IntArray, size: Int): Int {
            val mtf = moveToFront
            for (i in 0 until LITERAL_CONTEXTS) mtf[i] = i
            val v = mapSymbols
            var maxRun = 0
            var run = 0
            for (i in 0 until size) {
                val value = map[i]
                var index = 0
                while (mtf[index] != value) index++
                v[i] = index
                while (index > 0) {
                    mtf[index] = mtf[index - 1]
                    index--
                }
                mtf[0] = value
                if (v[i] == 0) {
                    run++
                    if (run > maxRun) maxRun = run
                } else {
                    run = 0
                }
            }
            val maxPrefix = if (maxRun > 0) minOf(log2Floor(maxRun), 6) else 0
            mapRunPrefix = maxPrefix
            var n = 0
            var i = 0
            while (i < size) {
                if (v[i] != 0) {
                    v[n++] = v[i] + maxPrefix
                    i++
                } else {
                    var reps = 1
                    while (i + reps < size && v[i + reps] == 0) reps++
                    i += reps
                    while (reps != 0) {
                        if (reps < (2 shl maxPrefix)) {
                            val prefix = log2Floor(reps)
                            v[n++] = prefix or ((reps - (1 shl prefix)) shl 9)
                            break
                        }
                        v[n++] = maxPrefix or (((1 shl maxPrefix) - 1) shl 9)
                        reps -= (2 shl maxPrefix) - 1
                    }
                }
            }
            return n
        }

        /** The estimated size of the context map [map] of [size] entries for [trees] codes. */
        private fun contextMapCost(map: IntArray, size: Int, trees: Int): Double {
            if (trees == 1) return 1.0
            val n = contextMapSymbols(map, size)
            val histogram = mapHistogram
            val alphabet = trees + mapRunPrefix
            histogram.fill(0, 0, alphabet)
            var extra = 0
            for (i in 0 until n) {
                val symbol = mapSymbols[i] and 0x1FF
                histogram[symbol]++
                if (symbol in 1..mapRunPrefix) extra += symbol
            }
            return 8.0 + populationCost(histogram, 0, alphabet, histogram, -1, costScratch) + extra
        }

        /** Writes the number of codes [trees] and, if more than one, the context map [map] of [size] entries. */
        private fun storeContextMap(map: IntArray, size: Int, trees: Int) {
            putVarLenUint8(trees - 1)
            if (trees == 1) return
            val n = contextMapSymbols(map, size)
            val prefix = mapRunPrefix
            val alphabet = trees + prefix
            val histogram = mapHistogram
            histogram.fill(0, 0, alphabet)
            for (i in 0 until n) histogram[mapSymbols[i] and 0x1FF]++
            putBits(if (prefix > 0) 1 else 0, 1)
            if (prefix > 0) putBits(prefix - 1, 4)
            buildAndStoreCode(histogram, 0, alphabet, mapLengths, mapCodes)
            for (i in 0 until n) {
                val symbol = mapSymbols[i] and 0x1FF
                putBits(mapCodes[symbol], mapLengths[symbol])
                if (symbol in 1..prefix) putBits(mapSymbols[i] ushr 9, symbol)
            }
            putBits(1, 1) // inverse move-to-front
        }

        // ---- Prefix codes

        /**
         * Builds the code of histogram[offset, offset + alphabet) into lengths and codes at the same offset, and writes
         * its description: simple for up to four symbols, else complex with the code lengths run-length coded as it is
         * smallest.
         */
        private fun buildAndStoreCode(histogram: IntArray, offset: Int, alphabet: Int, lengths: IntArray, codes: IntArray) {
            val used = codeBuilder.build(histogram, offset, alphabet, MAX_BITS, lengths, offset)
            if (used <= 4) {
                // The symbols by increasing length then value
                val symbols = tokens
                var n = 0
                for (s in 0 until alphabet) if (histogram[offset + s] != 0) symbols[n++] = s
                if (n == 0) symbols[n++] = 0
                for (i in 1 until n) {
                    val s = symbols[i]
                    var j = i
                    while (j > 0 && lengths[offset + symbols[j - 1]] > lengths[offset + s]) {
                        symbols[j] = symbols[j - 1]
                        j--
                    }
                    symbols[j] = s
                }
                putBits(1, 2)
                putBits(n - 1, 2)
                val bits = log2Floor(alphabet - 1) + 1
                for (i in 0 until n) putBits(symbols[i], bits)
                if (n == 4) putBits(if (lengths[offset + symbols[0]] == 1) 1 else 0, 1)
            } else {
                storeComplexCode(lengths, offset, alphabet)
            }
            canonicalCodes(lengths, offset, alphabet, codes)
        }

        /** Writes the description of the complex code of lengths[offset, offset + alphabet). */
        private fun storeComplexCode(lengths: IntArray, offset: Int, alphabet: Int) {
            var count = alphabet
            while (lengths[offset + count - 1] == 0) count--
            // The runs of zeros and of other lengths are coded or not, as it is smallest
            var bestVariant = 0
            var bestBits = Int.MAX_VALUE
            for (variant in 0 until 4) {
                val n = tokenize(lengths, offset, count, variant and 1 != 0, variant and 2 != 0)
                val bits = codeLengthCode(n)
                if (bits < bestBits) {
                    bestBits = bits
                    bestVariant = variant
                }
            }
            val n = tokenize(lengths, offset, count, bestVariant and 1 != 0, bestVariant and 2 != 0)
            codeLengthCode(n)
            val clLengths = codeLengthLengths
            var codesToStore = CODE_LENGTH_CODES
            var used = 0
            for (s in 0 until CODE_LENGTH_CODES) if (clLengths[s] != 0) used++
            // A single code length symbol is sent with length 1 among all 18 code lengths, and its code has no bits
            if (used > 1) while (clLengths[STORAGE_ORDER[codesToStore - 1]] == 0) codesToStore--
            var skip = 0
            if (clLengths[STORAGE_ORDER[0]] == 0 && clLengths[STORAGE_ORDER[1]] == 0) {
                skip = if (clLengths[STORAGE_ORDER[2]] == 0) 3 else 2
            }
            putBits(skip, 2)
            for (i in skip until codesToStore) {
                val l = clLengths[STORAGE_ORDER[i]]
                putBits(CODE_LENGTH_CODE_SYMBOLS[l], CODE_LENGTH_CODE_BITS[l])
            }
            if (used == 1) clLengths.fill(0)
            canonicalCodes(clLengths, 0, CODE_LENGTH_CODES, codeLengthCodes)
            val tokens = tokens
            for (i in 0 until n) {
                val token = tokens[i]
                val symbol = token and 31
                putBits(codeLengthCodes[symbol], clLengths[symbol])
                if (symbol == 16) putBits(token ushr 5, 2) else if (symbol == 17) putBits(token ushr 5, 3)
            }
        }

        /**
         * Builds the code of the code lengths of the [n] [tokens] into [codeLengthLengths], returning the size in bits of
         * the description of the code.
         */
        private fun codeLengthCode(n: Int): Int {
            val histogram = codeLengthHistogram
            histogram.fill(0)
            val tokens = tokens
            var extra = 0
            for (i in 0 until n) {
                val symbol = tokens[i] and 31
                histogram[symbol]++
                if (symbol == 16) extra += 2 else if (symbol == 17) extra += 3
            }
            val lengths = codeLengthLengths
            val used = codeBuilder.build(histogram, 0, CODE_LENGTH_CODES, MAX_CODE_LENGTH_BITS, lengths, 0)
            var bits = 2 + extra
            var codesToStore = CODE_LENGTH_CODES
            if (used <= 1) {
                // A single symbol: sent with length 1 among all 18 code lengths, its code has no bits
                for (s in 0 until CODE_LENGTH_CODES) if (histogram[s] != 0) lengths[s] = 1
            } else {
                while (lengths[STORAGE_ORDER[codesToStore - 1]] == 0) codesToStore--
            }
            var skip = 0
            if (lengths[STORAGE_ORDER[0]] == 0 && lengths[STORAGE_ORDER[1]] == 0) {
                skip = if (lengths[STORAGE_ORDER[2]] == 0) 3 else 2
            }
            for (i in skip until codesToStore) bits += CODE_LENGTH_CODE_BITS[lengths[STORAGE_ORDER[i]]]
            if (used > 1) for (s in 0 until CODE_LENGTH_CODES) bits += histogram[s] * lengths[s]
            return bits
        }

        /**
         * Run-length codes the [count] code lengths at lengths[offset...] into [tokens] (a code length, or a repeat code
         * 16 or 17 with its extra bits shl 5), the runs of zeros if [zeros] and those of other lengths if [nonZeros]
         * (brotli's), returning their number.
         */
        private fun tokenize(lengths: IntArray, offset: Int, count: Int, zeros: Boolean, nonZeros: Boolean): Int {
            val tokens = tokens
            var n = 0
            var previous = 8
            var i = 0
            while (i < count) {
                val value = lengths[offset + i]
                var reps = 1
                if ((value != 0 && nonZeros) || (value == 0 && zeros)) {
                    while (i + reps < count && lengths[offset + i + reps] == value) reps++
                }
                i += reps
                if (value == 0) {
                    if (reps == 11) {
                        tokens[n++] = 0
                        reps--
                    }
                    if (reps < 3) {
                        repeat(reps) { tokens[n++] = 0 }
                    } else {
                        val first = n
                        reps -= 3
                        while (true) {
                            tokens[n++] = 17 or ((reps and 7) shl 5)
                            reps = reps ushr 3
                            if (reps == 0) break
                            reps--
                        }
                        reverse(tokens, first, n)
                    }
                } else {
                    if (previous != value) {
                        tokens[n++] = value
                        reps--
                    }
                    if (reps == 7) {
                        tokens[n++] = value
                        reps--
                    }
                    if (reps < 3) {
                        repeat(reps) { tokens[n++] = value }
                    } else {
                        val first = n
                        reps -= 3
                        while (true) {
                            tokens[n++] = 16 or ((reps and 3) shl 5)
                            reps = reps ushr 2
                            if (reps == 0) break
                            reps--
                        }
                        reverse(tokens, first, n)
                    }
                    previous = value
                }
            }
            return n
        }

        private fun reverse(a: IntArray, from: Int, to: Int) {
            var i = from
            var j = to - 1
            while (i < j) {
                val t = a[i]
                a[i] = a[j]
                a[j] = t
                i++
                j--
            }
        }

        /**
         * Sets codes[offset, offset + count) to the canonical codes of the lengths at the same offset, bit-reversed as
         * they are sent least significant bit first.
         */
        private fun canonicalCodes(lengths: IntArray, offset: Int, count: Int, codes: IntArray) {
            val counts = lengthCounts
            counts.fill(0)
            for (s in offset until offset + count) counts[lengths[s]]++
            counts[0] = 0
            val next = nextCodes
            var code = 0
            for (bits in 1..MAX_BITS) {
                code = (code + counts[bits - 1]) shl 1
                next[bits] = code
            }
            for (s in offset until offset + count) {
                val length = lengths[s]
                if (length == 0) {
                    codes[s] = 0
                    continue
                }
                val c = next[length]++
                var reversed = 0
                for (i in 0 until length) reversed = reversed or (((c ushr i) and 1) shl (length - 1 - i))
                codes[s] = reversed
            }
        }

        // ---- Commands

        /** Writes the commands [from, to), which produce the input from [begin], with the codes built. */
        private fun writeCommands(from: Int, to: Int, begin: Int) {
            val b = input
            val lut = CONTEXT_LUT
            val lutLast = literalContextMode * 512
            val lutSecond = lutLast + 256
            val treeBase = literalTreeBase
            val literalCodes = literalCodes
            val literalLengths = literalLengths
            val alphabet = distanceAlphabet
            var pos = begin
            var p1 = if (begin > start) b[begin - 1].toInt() and 0xFF else 0
            var p2 = if (begin > start + 1) b[begin - 2].toInt() and 0xFF else 0
            for (c in from until to) {
                val symbol = commandSymbols[c]
                putBits(commandCodes[symbol], commandLengths[symbol])
                val insert = commandInserts[c]
                val insertCode = insertLengthCode(insert)
                val insertExtra = INSERT_EXTRA[insertCode]
                if (insertExtra > 0) putBits(insert - INSERT_BASE[insertCode], insertExtra)
                val copy = commandCopies[c]
                if (copy > 0) {
                    val copyCode = copyLengthCode(copy)
                    val copyExtra = COPY_EXTRA[copyCode]
                    if (copyExtra > 0) putBits(copy - COPY_BASE[copyCode], copyExtra)
                }
                for (k in 0 until insert) {
                    val v = b[pos++].toInt() and 0xFF
                    val index = treeBase[lut[lutLast + p1] or lut[lutSecond + p2]] or v
                    putBits(literalCodes[index], literalLengths[index])
                    p2 = p1
                    p1 = v
                }
                if (copy > 0) {
                    val distanceSymbol = commandDistanceSymbols[c]
                    if (distanceSymbol >= 0) {
                        val index = distanceContextMap[if (copy > 4) 3 else copy - 2] * alphabet + distanceSymbol
                        putBits(distanceCodes[index], distanceLengths[index])
                        val extra = distanceExtraBits[distanceSymbol]
                        if (extra > 0) putBits(commandDistanceExtras[c], extra)
                    }
                    pos += copy
                    p1 = b[pos - 1].toInt() and 0xFF
                    p2 = b[pos - 2].toInt() and 0xFF
                }
            }
        }

        // ---- Bits

        /** Appends the [n] bits (at most 24) of [value], least significant first. */
        private fun putBits(value: Int, n: Int) {
            var buffer = bitBuffer or (value shl bitCount)
            var count = bitCount + n
            if (count >= 8) {
                if (outSize + 4 > out.size) ensureCapacity(4)
                val out = out
                var o = outSize
                do {
                    out[o++] = buffer.toByte()
                    buffer = buffer ushr 8
                    count -= 8
                } while (count >= 8)
                outSize = o
            }
            bitBuffer = buffer
            bitCount = count
        }

        private fun putVarLenUint8(n: Int) {
            if (n == 0) {
                putBits(0, 1)
            } else {
                val bits = log2Floor(n)
                putBits(1, 1)
                putBits(bits, 3)
                putBits(n - (1 shl bits), bits)
            }
        }

        private fun alignToByte() {
            if (bitCount > 0) {
                ensureCapacity(1)
                out[outSize++] = bitBuffer.toByte()
            }
            bitBuffer = 0
            bitCount = 0
        }

        private fun ensureCapacity(extra: Int) {
            if (outSize + extra > out.size) out = out.copyOf(maxOf(out.size + (out.size ushr 1), outSize + extra + 1024))
        }
    }

    /**
     * Computes the lengths of optimal prefix codes limited in length: Huffman codes, or package-merge when they are too
     * long, reusing its arrays from one code to the next.
     */
    private class CodeBuilder {
        private val sorted = IntArray(MAX_SYMBOLS)
        private val leafSymbols = IntArray(MAX_SYMBOLS)
        private val leafWeights = IntArray(MAX_SYMBOLS)
        private val leafParents = IntArray(MAX_SYMBOLS)
        private val nodeWeights = IntArray(MAX_SYMBOLS)
        private val nodeParents = IntArray(MAX_SYMBOLS)
        private var previous = IntArray(2 * MAX_SYMBOLS)
        private var current = IntArray(2 * MAX_SYMBOLS)

        /** Whether each item of the list of each level is a leaf, or a package of two items of the next level. */
        private val leaves = BooleanArray(MAX_BITS * 2 * MAX_SYMBOLS)

        /**
         * Sets lengths[lengthsOffset, + count) to those of an optimal code of at most [maxBits] bits for
         * frequencies[offset, offset + count), returning the number of symbols used; with fewer than two, all the lengths
         * are 0 (a code of one symbol takes no bits).
         */
        fun build(frequencies: IntArray, offset: Int, count: Int, maxBits: Int, lengths: IntArray, lengthsOffset: Int): Int {
            var n = 0
            var max = 0
            for (s in 0 until count) {
                lengths[lengthsOffset + s] = 0
                val f = frequencies[offset + s]
                if (f != 0) {
                    n++
                    if (f > max) max = f
                }
            }
            if (n < 2) return n
            // The frequencies are scaled down to fit with the symbol in the sort keys
            var shift = 0
            while ((max ushr shift) >= (1 shl 21)) shift++
            n = 0
            for (s in 0 until count) {
                val f = frequencies[offset + s]
                if (f != 0) sorted[n++] = (maxOf(1, f ushr shift) shl 10) or s
            }
            sorted.sort(0, n)
            for (i in 0 until n) {
                leafSymbols[i] = sorted[i] and 0x3FF
                leafWeights[i] = sorted[i] ushr 10
            }
            if (huffman(n, maxBits, lengths, lengthsOffset)) return n
            for (i in 0 until n) lengths[lengthsOffset + leafSymbols[i]] = 0
            packageMerge(n, maxBits, lengths, lengthsOffset)
            return n
        }

        /**
         * Sets the lengths of a Huffman code for the [n] sorted leaves, built with two queues (the leaves, and the nodes
         * in the order they are made), returning false if it is longer than [maxBits].
         */
        private fun huffman(n: Int, maxBits: Int, lengths: IntArray, lengthsOffset: Int): Boolean {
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
                lengths[lengthsOffset + leafSymbols[i]] = length
                if (length > max) max = length
            }
            return max <= maxBits
        }

        /** Sets the lengths of an optimal code of at most [maxBits] for the [n] sorted leaves (package-merge). */
        private fun packageMerge(n: Int, maxBits: Int, lengths: IntArray, lengthsOffset: Int) {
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
                for (i in 0 until leafCount) lengths[lengthsOffset + leafSymbols[i]]++
                selected = 2 * (selected - leafCount)
            }
        }

        private companion object {
            const val MAX_SYMBOLS = COMMANDS
        }
    }
}
