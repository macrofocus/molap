/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * Written after Brotli, Copyright (c) 2009, 2010, 2013-2016 by the Brotli Authors (MIT licence):
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.compression

/**
 * Decompresses Brotli data (RFC 7932) in common code, so that the applications read the BROTLI-compressed pages of
 * the Parquet files written by other tools (pyarrow, Spark, DuckDB) on every platform.
 *
 * The whole output is decoded into one array, which also serves as the window of the backward references: there is
 * no streaming and no ring buffer. The whole format is supported: the windows of 10 to 24 bits (and of up to 30 bits
 * in the large-window variant of the brotli tool), the metadata and uncompressed meta-blocks, the block types and
 * block switches of the literals, the commands and the distances, the 4 context modes and the context maps, the
 * distance codes, and the static dictionary of [BrotliDictionary] with its 121 transforms.
 */
internal object BrotliDecoder {
    /**
     * Decompresses the Brotli stream in bytes[offset, offset + length). [size] is the expected decompressed size when
     * known (Parquet knows it), used to allocate the output once; 0 if unknown.
     * Throws IllegalArgumentException on corrupt or truncated input: it never loops forever and never reads out of bounds.
     */
    fun decompress(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, size: Int = 0): ByteArray {
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length) { "Invalid range" }
        require(size >= 0) { "Invalid size" }
        try {
            return BrotliStream(bytes, offset, offset + length, size).decompress()
        } catch (e: IndexOutOfBoundsException) {
            // The bounds are checked where the input and the output are accessed: this is only a safety net
            throw IllegalArgumentException("Corrupt Brotli data", e)
        }
    }
}

/**
 * The decoding tables of a group of prefix codes, one after the other in [table], that of code i from offsets[i].
 *
 * A table is indexed by the next [ROOT_BITS] bits of input (or fewer for the code length code). Its entries are the
 * number of bits of the code shl 16 or the symbol; for the codes longer than ROOT_BITS, they are ROOT_BITS plus the
 * number of bits of a second-level table shl 16 or the position of that table from the entry, a table indexed by the
 * following bits, whose entries hold the number of bits after the first ROOT_BITS.
 */
private class PrefixCodes(capacity: Int) {
    var table = IntArray(capacity)
    var size = 0
    val offsets = IntArray(256)

    fun ensureCapacity(n: Int) {
        if (n > table.size) table = table.copyOf(maxOf(n, 2 * table.size))
    }
}

private const val ROOT_BITS = 8
private const val MAX_CODE_LENGTH = 15

/** The bits of the bytes reversed, to index the tables by the codes, whose first bit is the highest. */
private val REVERSED = IntArray(256) { b ->
    var r = 0
    for (i in 0 until 8) r = r or (((b ushr i) and 1) shl (7 - i))
    r
}

/** The [length] lowest bits of [code] reversed. */
private fun reverse(code: Int, length: Int): Int = ((REVERSED[code and 0xFF] shl 8) or REVERSED[code ushr 8]) ushr (16 - length)

/**
 * Decodes the Brotli stream in [begin, end) of [input] into one array, of [size] bytes when known: the stream header
 * (the window size), then the meta-blocks (RFC 7932 9.2): metadata, uncompressed, or compressed with their prefix
 * codes, block types and context maps, followed by the commands, each of which inserts literals then copies a string
 * from the output or from the static dictionary.
 */
private class BrotliStream(private val input: ByteArray, begin: Int, private val end: Int, size: Int) {
    // The bit reader: the bits of [acc] from the lowest, of which [bitCount] are valid, then the input from [position]
    private var position = begin
    private var acc = 0
    private var bitCount = 0

    private var out = ByteArray(size)
    private var outSize = 0

    /** The largest distance of a backward reference into the output: the farther ones reach the static dictionary. */
    private var maxBackwardDistance = 0
    private var largeWindow = false

    /** The last 4 distances, the last one at index distanceIndex - 1 (modulo 4). */
    private val lastDistances = intArrayOf(16, 15, 11, 4)
    private var distanceIndex = 4

    /** The number of dictionary references that produced no byte, bounded to stop on the streams that never end. */
    private var emptyWords = 0
    private val maxEmptyWords = if (end - begin > Int.MAX_VALUE / 8 - 64) Int.MAX_VALUE else 8 * (end - begin) + 64

    // The prefix codes of the current meta-block, their tables growing as needed
    private val literalCodes = PrefixCodes(1024)
    private val commandCodes = PrefixCodes(1280)
    private val distanceCodes = PrefixCodes(1024)
    private val blockTypeCodes = PrefixCodes(0)
    private val blockCountCodes = PrefixCodes(0)
    private val contextMapCodes = PrefixCodes(0)
    private val codeLengthCodes = PrefixCodes(32)

    // Scratch arrays to read and build the prefix codes
    private val codeLengths = IntArray(MAX_DISTANCE_ALPHABET)
    private val codeLengthCodeLengths = IntArray(CODE_LENGTH_CODES)
    private val usedSymbols = IntArray(MAX_DISTANCE_ALPHABET)
    private val sortedSymbols = IntArray(MAX_DISTANCE_ALPHABET)
    private val lengthCounts = IntArray(MAX_CODE_LENGTH + 1)
    private val nextSymbol = IntArray(MAX_CODE_LENGTH + 1)
    private val simpleSymbols = IntArray(4)

    // The block types of the literals, the commands and the distances: their number, the current and the previous one
    private val blockTypes = IntArray(3)
    private val currentType = IntArray(3)
    private val previousType = IntArray(3)
    private var literalBlockLength = 0
    private var commandBlockLength = 0
    private var distanceBlockLength = 0

    /** The context mode of each literal block type. */
    private val contextModes = IntArray(256)

    /** The literal context map, 64 entries by block type, as the offsets of the tables of [literalCodes]. */
    private var literalMap = IntArray(64)

    /** Whether all the contexts of a literal block type map to the same prefix code. */
    private val literalTrivial = BooleanArray(256)

    /** The distance context map, 4 entries by block type, as the offsets of the tables of [distanceCodes]. */
    private var distanceMap = IntArray(4)

    // The state of the current block types
    private var literalSlice = 0
    private var literalTree = 0
    private var literalOffset1 = 0
    private var literalOffset2 = 0
    private var trivialContext = true
    private var commandTree = 0
    private var distanceSlice = 0

    // The distance codes of the current meta-block: distance = offset + (extra bits shl postfixBits)
    private var postfixBits = 0
    private val distanceOffsets = IntArray(MAX_DISTANCE_ALPHABET)
    private val distanceExtraBits = IntArray(MAX_DISTANCE_ALPHABET)

    fun decompress(): ByteArray {
        require(position < end) { "No Brotli data" }
        windowBits()
        do {
            val last = bits(1) != 0
            // An empty last meta-block ends the stream
            if (last && bits(1) != 0) break
            val nibbles = bits(2)
            if (nibbles == 3) {
                metadata()
            } else {
                val length = metaBlockLength(nibbles + 4)
                if (!last && bits(1) != 0) uncompressed(length) else compressed(length)
            }
            checkNotTruncated()
        } while (!last)
        jumpToByteBoundary()
        checkNotTruncated()
        require(bytePosition() == end) { "Data after the end of the Brotli stream" }
        return if (outSize == out.size) out else out.copyOf(outSize)
    }

    // ---- The bit reader

    /** Adds 16 bits to [acc], which holds fewer than 16, zeros past the end of the input. */
    private fun fill() {
        val p = position
        if (p <= end - 2) {
            acc = acc or (((input[p].toInt() and 0xFF) or ((input[p + 1].toInt() and 0xFF) shl 8)) shl bitCount)
        } else {
            // Close to the end. Well-formed data never needs more than 2 bytes past it: beyond, it is truncated
            require(p - end < 8) { "Truncated Brotli data" }
            if (p < end) acc = acc or ((input[p].toInt() and 0xFF) shl bitCount)
        }
        position = p + 2
        bitCount += 16
    }

    /** Reads [n] bits, at most 30. */
    private fun bits(n: Int): Int {
        if (bitCount < n) {
            // More than a refill: in two parts
            if (n > 16) return bits(16) or (bits(n - 16) shl 16)
            fill()
        }
        val value = acc and ((1 shl n) - 1)
        acc = acc ushr n
        bitCount -= n
        return value
    }

    /** Decodes a symbol with the prefix code of [table] at [offset]. */
    private fun readSymbol(table: IntArray, offset: Int): Int {
        if (bitCount < MAX_CODE_LENGTH) fill()
        var index = offset + (acc and 0xFF)
        var entry = table[index]
        var n = entry ushr 16
        if (n > ROOT_BITS) {
            // A second-level table, indexed by the bits after the first 8
            acc = acc ushr ROOT_BITS
            bitCount -= ROOT_BITS
            index += (entry and 0xFFFF) + (acc and ((1 shl (n - ROOT_BITS)) - 1))
            entry = table[index]
            n = entry ushr 16
        }
        acc = acc ushr n
        bitCount -= n
        return entry and 0xFFFF
    }

    /** Skips the bits up to the next byte boundary, which must be zeros. */
    private fun jumpToByteBoundary() {
        require(bits(bitCount and 7) == 0) { "Non-zero padding bits" }
    }

    /** The position of the next byte of input, at a byte boundary. */
    private fun bytePosition(): Int = position - (bitCount ushr 3)

    /** Reads the bits from position [p] of the input, after bytes read directly. */
    private fun restartAt(p: Int) {
        position = p
        acc = 0
        bitCount = 0
    }

    /** Checks that the bits read so far were in the input, the reader reading zeros past its end. */
    private fun checkNotTruncated() {
        require(position - end <= (bitCount ushr 3)) { "Truncated Brotli data" }
    }

    private fun ensureCapacity(extra: Int) {
        require(extra <= MAX_OUTPUT - outSize) { "Too large" }
        val needed = outSize + extra
        if (needed > out.size) {
            val doubled = if (out.size >= MAX_OUTPUT / 2) MAX_OUTPUT else 2 * out.size
            out = out.copyOf(maxOf(doubled, needed))
        }
    }

    // ---- The stream and meta-block headers

    /** Reads the window size (RFC 7932 9.1), which sets the largest distance into the output. */
    private fun windowBits() {
        var windowBits = 16
        if (bits(1) != 0) {
            val n = bits(3)
            if (n != 0) {
                windowBits = 17 + n
            } else {
                val m = bits(3)
                if (m == 1) {
                    // The large-window variant (not in the RFC): a reserved bit, then the window size in 6 bits
                    require(bits(1) == 0) { "Invalid window size" }
                    windowBits = bits(6)
                    require(windowBits in 10..30) { "Invalid window size" }
                    largeWindow = true
                } else {
                    windowBits = if (m == 0) 17 else 8 + m
                }
            }
        }
        maxBackwardDistance = (1 shl windowBits) - 16
    }

    /** Reads MLEN - 1 in [nibbles] nibbles. */
    private fun metaBlockLength(nibbles: Int): Int {
        var length = 0
        for (i in 0 until nibbles) {
            val v = bits(4)
            require(v != 0 || i < nibbles - 1 || nibbles == 4) { "Invalid meta-block length" }
            length = length or (v shl (4 * i))
        }
        return length + 1
    }

    /** Skips a metadata meta-block. */
    private fun metadata() {
        require(bits(1) == 0) { "Reserved bit set" }
        val lengthBytes = bits(2)
        var length = 0
        if (lengthBytes > 0) {
            for (i in 0 until lengthBytes) {
                val b = bits(8)
                require(b != 0 || i < lengthBytes - 1 || lengthBytes == 1) { "Invalid metadata length" }
                length = length or (b shl (8 * i))
            }
            length++
        }
        jumpToByteBoundary()
        val p = bytePosition()
        require(p <= end && length <= end - p) { "Truncated Brotli data" }
        restartAt(p + length)
    }

    /** Copies an uncompressed meta-block of [length] bytes. */
    private fun uncompressed(length: Int) {
        jumpToByteBoundary()
        val p = bytePosition()
        require(p <= end && length <= end - p) { "Truncated Brotli data" }
        ensureCapacity(length)
        input.copyInto(out, outSize, p, p + length)
        outSize += length
        restartAt(p + length)
    }

    /**
     * Decodes a compressed meta-block of [length] bytes: its header (RFC 7932 9.2), with the block types, the
     * distance parameters, the context modes and maps and the prefix codes, then its commands.
     */
    private fun compressed(length: Int) {
        ensureCapacity(length)
        blockTypeCodes.size = 0
        blockCountCodes.size = 0
        for (category in 0..2) {
            val types = varLengthUint8() + 1
            blockTypes[category] = types
            currentType[category] = 0
            previousType[category] = 1
            var blockLength = Int.MAX_VALUE
            if (types >= 2) {
                blockTypeCodes.offsets[category] = readPrefixCode(blockTypeCodes, types + 2, types + 2)
                blockCountCodes.offsets[category] = readPrefixCode(blockCountCodes, BLOCK_LENGTH_CODES, BLOCK_LENGTH_CODES)
                blockLength = readBlockLength(category)
            }
            when (category) {
                LITERALS -> literalBlockLength = blockLength
                COMMANDS -> commandBlockLength = blockLength
                else -> distanceBlockLength = blockLength
            }
        }

        postfixBits = bits(2)
        val directCodes = bits(4) shl postfixBits
        val literalTypes = blockTypes[LITERALS]
        for (type in 0 until literalTypes) contextModes[type] = bits(2)

        val literalTrees = varLengthUint8() + 1
        val literalMapSize = literalTypes shl 6
        if (literalMap.size < literalMapSize) literalMap = IntArray(literalMapSize)
        readContextMap(literalMap, literalMapSize, literalTrees)
        val distanceTrees = varLengthUint8() + 1
        val distanceMapSize = blockTypes[DISTANCES] shl 2
        if (distanceMap.size < distanceMapSize) distanceMap = IntArray(distanceMapSize)
        readContextMap(distanceMap, distanceMapSize, distanceTrees)

        literalCodes.size = 0
        for (i in 0 until literalTrees) literalCodes.offsets[i] = readPrefixCode(literalCodes, 256, 256)
        commandCodes.size = 0
        for (i in 0 until blockTypes[COMMANDS]) commandCodes.offsets[i] = readPrefixCode(commandCodes, COMMAND_CODES, COMMAND_CODES)
        val distanceAlphabet: Int
        val distanceLimit: Int
        if (largeWindow) {
            distanceAlphabet = NUM_SHORT_CODES + directCodes + (62 shl (postfixBits + 1))
            distanceLimit = largeDistanceLimit(postfixBits, directCodes)
        } else {
            distanceAlphabet = NUM_SHORT_CODES + directCodes + (24 shl (postfixBits + 1))
            distanceLimit = distanceAlphabet
        }
        distanceCodes.size = 0
        for (i in 0 until distanceTrees) distanceCodes.offsets[i] = readPrefixCode(distanceCodes, distanceAlphabet, distanceLimit)
        distanceTable(directCodes, distanceLimit)

        // The context maps to the offsets of the tables
        for (i in 0 until literalMapSize) literalMap[i] = literalCodes.offsets[literalMap[i]]
        for (type in 0 until literalTypes) {
            val first = literalMap[type shl 6]
            var trivial = true
            for (i in (type shl 6) + 1 until ((type + 1) shl 6)) if (literalMap[i] != first) trivial = false
            literalTrivial[type] = trivial
        }
        for (i in 0 until distanceMapSize) distanceMap[i] = distanceCodes.offsets[distanceMap[i]]

        setLiteralBlockType(0)
        commandTree = commandCodes.offsets[0]
        distanceSlice = 0
        commands(length)
    }

    /** Reads a number from 0 to 255 in 1 to 11 bits (NBLTYPES - 1 and NTREES - 1). */
    private fun varLengthUint8(): Int {
        if (bits(1) == 0) return 0
        val n = bits(3)
        return if (n == 0) 1 else (1 shl n) + bits(n)
    }

    /**
     * The size of the distance alphabet of the large windows, without the codes of the distances larger than
     * MAX_ALLOWED_DISTANCE (BrotliCalculateDistanceCodeLimit of the reference decoder).
     */
    private fun largeDistanceLimit(postfixBits: Int, directCodes: Int): Int {
        // The first forbidden distance, without the direct codes and the postfix, plus the 4 of the offsets
        val offset = ((MAX_ALLOWED_DISTANCE.toLong() - directCodes) shr postfixBits) + 4
        val extraBits = 63 - (offset / 2).countLeadingZeroBits()
        val half = ((offset shr extraBits) and 1).toInt()
        // The group (the extra bits and half) of the forbidden distance, then the last allowed one
        val group = ((extraBits - 1) shl 1) or half
        if (group == 0) return NUM_SHORT_CODES + directCodes
        return (((group - 1) shl postfixBits) or ((1 shl postfixBits) - 1)) + directCodes + NUM_SHORT_CODES + 1
    }

    /** Sets the offsets and extra bits of the distance codes from 16 to [limit] (RFC 7932 4). */
    private fun distanceTable(directCodes: Int, limit: Int) {
        val postfixMask = (1 shl postfixBits) - 1
        for (code in NUM_SHORT_CODES until limit) {
            if (code < NUM_SHORT_CODES + directCodes) {
                distanceOffsets[code] = code - NUM_SHORT_CODES + 1
                distanceExtraBits[code] = 0
            } else {
                val c = code - NUM_SHORT_CODES - directCodes
                val high = c ushr postfixBits
                val n = (high ushr 1) + 1
                val offset = ((2 + (high and 1)) shl n) - 4
                distanceOffsets[code] = (offset shl postfixBits) + (c and postfixMask) + directCodes + 1
                distanceExtraBits[code] = n
            }
        }
    }

    // ---- Prefix codes and context maps

    /**
     * Reads the description of a prefix code (RFC 7932 3.4 and 3.5) of [alphabetSize] symbols, of which only the
     * first [limit] may occur, and adds its table to [codes]; returns its offset.
     */
    private fun readPrefixCode(codes: PrefixCodes, alphabetSize: Int, limit: Int): Int {
        val skip = bits(2)
        return if (skip == 1) simplePrefixCode(codes, alphabetSize, limit) else complexPrefixCode(codes, skip, limit)
    }

    /** A simple prefix code: 1 to 4 symbols, with code lengths that depend only on their number. */
    private fun simplePrefixCode(codes: PrefixCodes, alphabetSize: Int, limit: Int): Int {
        val count = bits(2) + 1
        val width = 32 - (alphabetSize - 1).countLeadingZeroBits()
        val symbols = simpleSymbols
        for (i in 0 until count) {
            val symbol = bits(width)
            require(symbol < limit) { "Invalid prefix code" }
            for (j in 0 until i) require(symbols[j] != symbol) { "Invalid prefix code" }
            symbols[i] = symbol
        }
        if (count == 1) return addSingleSymbol(codes, symbols[0], ROOT_BITS)
        val lengths = codeLengths
        when (count) {
            2 -> {
                lengths[symbols[0]] = 1
                lengths[symbols[1]] = 1
            }
            3 -> {
                lengths[symbols[0]] = 1
                lengths[symbols[1]] = 2
                lengths[symbols[2]] = 2
            }
            else -> if (bits(1) == 0) {
                for (i in 0..3) lengths[symbols[i]] = 2
            } else {
                lengths[symbols[0]] = 1
                lengths[symbols[1]] = 2
                lengths[symbols[2]] = 3
                lengths[symbols[3]] = 3
            }
        }
        // The symbols in increasing order
        val used = usedSymbols
        for (i in 0 until count) {
            var j = i
            while (j > 0 && used[j - 1] > symbols[i]) {
                used[j] = used[j - 1]
                j--
            }
            used[j] = symbols[i]
        }
        return addCode(codes, lengths, used, count, ROOT_BITS)
    }

    /**
     * A complex prefix code: the code lengths of the symbols, themselves prefix-coded with a code whose code lengths
     * come first, the first [skip] of them omitted.
     */
    private fun complexPrefixCode(codes: PrefixCodes, skip: Int, limit: Int): Int {
        // The code lengths of the code length code, in a static code of 2 to 4 bits, until their Kraft sum is 1
        val codeLengthLengths = codeLengthCodeLengths
        codeLengthLengths.fill(0)
        var space = 32
        var nonZero = 0
        var single = 0
        for (i in skip until CODE_LENGTH_CODES) {
            if (bitCount < 4) fill()
            val entry = CODE_LENGTH_CODE_LENGTHS[acc and 15]
            val n = entry ushr 16
            acc = acc ushr n
            bitCount -= n
            val v = entry and 0xFFFF
            codeLengthLengths[CODE_LENGTH_ORDER[i]] = v
            if (v != 0) {
                space -= 32 ushr v
                nonZero++
                single = CODE_LENGTH_ORDER[i]
                if (space <= 0) break
            }
        }
        require(nonZero == 1 || space == 0) { "Invalid code length code" }
        val clCodes = codeLengthCodes
        clCodes.size = 0
        if (nonZero == 1) {
            addSingleSymbol(clCodes, single, 5)
        } else {
            var n = 0
            for (s in 0 until CODE_LENGTH_CODES) if (codeLengthLengths[s] != 0) usedSymbols[n++] = s
            addCode(clCodes, codeLengthLengths, usedSymbols, n, 5)
        }
        val clTable = clCodes.table

        // The code lengths of the symbols, with runs of the previous non-zero length (16) and of zeros (17). Only the
        // non-zero ones are kept, with the list of their symbols
        val lengths = codeLengths
        val used = usedSymbols
        var count = 0
        var symbol = 0
        var previous = 8
        var repeat = 0
        var repeatLength = 0
        space = 1 shl MAX_CODE_LENGTH
        while (symbol < limit && space > 0) {
            if (bitCount < 5) fill()
            val entry = clTable[acc and 31]
            val n = entry ushr 16
            acc = acc ushr n
            bitCount -= n
            val length = entry and 0xFFFF
            if (length < 16) {
                repeat = 0
                if (length != 0) {
                    lengths[symbol] = length
                    used[count++] = symbol
                    previous = length
                    space -= (1 shl MAX_CODE_LENGTH) ushr length
                }
                symbol++
            } else {
                // A run extending the previous one of the same kind: (previous run - 2) shl extra bits, plus 3 + extra
                val extraBits = if (length == 16) 2 else 3
                val newLength = if (length == 16) previous else 0
                if (repeatLength != newLength) {
                    repeat = 0
                    repeatLength = newLength
                }
                val old = repeat
                if (repeat > 0) repeat = (repeat - 2) shl extraBits
                repeat += bits(extraBits) + 3
                val delta = repeat - old
                require(delta <= limit - symbol) { "Invalid code lengths" }
                if (newLength != 0) {
                    for (k in symbol until symbol + delta) {
                        lengths[k] = newLength
                        used[count++] = k
                    }
                    space -= delta shl (MAX_CODE_LENGTH - newLength)
                }
                symbol += delta
            }
        }
        require(space == 0) { "Invalid code lengths" }
        return addCode(codes, lengths, used, count, ROOT_BITS)
    }

    /** Adds the table of a code of one symbol, which takes no bits, to [codes]; returns its offset. */
    private fun addSingleSymbol(codes: PrefixCodes, symbol: Int, rootBits: Int): Int {
        val start = codes.size
        val n = 1 shl rootBits
        codes.ensureCapacity(start + n)
        codes.table.fill(symbol, start, start + n)
        codes.size = start + n
        return start
    }

    /**
     * Adds the table of the canonical prefix code of the [count] symbols of [used], in increasing order, of code
     * [lengths] (a complete code), to [codes]; returns its offset.
     */
    private fun addCode(codes: PrefixCodes, lengths: IntArray, used: IntArray, count: Int, rootBits: Int): Int {
        // The symbols sorted by code length, then by value: the order of their codes
        val counts = lengthCounts
        counts.fill(0)
        for (i in 0 until count) counts[lengths[used[i]]]++
        var n = 0
        for (length in 1..MAX_CODE_LENGTH) {
            nextSymbol[length] = n
            n += counts[length]
        }
        val sorted = sortedSymbols
        for (i in 0 until count) {
            val s = used[i]
            sorted[nextSymbol[lengths[s]]++] = s
        }

        val start = codes.size
        val rootSize = 1 shl rootBits
        codes.ensureCapacity(start + rootSize)
        var table = codes.table
        // The code of the next symbol, its first bit the highest, and its index in sorted
        var code = 0
        var i = 0
        for (length in 1..rootBits) {
            for (k in 0 until counts[length]) {
                val entry = (length shl 16) or sorted[i++]
                var index = reverse(code, length)
                while (index < rootSize) {
                    table[start + index] = entry
                    index += 1 shl length
                }
                code++
            }
            code = code shl 1
        }
        // The longer codes, in second-level tables, one for each value of their first rootBits bits
        var size = rootSize
        var low = -1
        var subStart = 0
        var subSize = 0
        for (length in rootBits + 1..MAX_CODE_LENGTH) {
            while (counts[length] > 0) {
                val reversed = reverse(code, length)
                if (reversed and (rootSize - 1) != low) {
                    low = reversed and (rootSize - 1)
                    val subBits = subTableBits(counts, length, rootBits)
                    subStart = start + size
                    subSize = 1 shl subBits
                    size += subSize
                    codes.ensureCapacity(start + size)
                    table = codes.table
                    table[start + low] = ((rootBits + subBits) shl 16) or (subStart - start - low)
                }
                val entry = ((length - rootBits) shl 16) or sorted[i++]
                var index = reversed ushr rootBits
                while (index < subSize) {
                    table[subStart + index] = entry
                    index += 1 shl (length - rootBits)
                }
                code++
                counts[length]--
            }
            code = code shl 1
        }
        codes.size = start + size
        return start
    }

    /** The number of index bits of the second-level table of the codes from [length] bits: as many as they fill. */
    private fun subTableBits(counts: IntArray, length: Int, rootBits: Int): Int {
        var n = length
        var left = 1 shl (n - rootBits)
        while (n < MAX_CODE_LENGTH) {
            left -= counts[n]
            if (left <= 0) break
            n++
            left = left shl 1
        }
        return n - rootBits
    }

    /**
     * Reads a context map (RFC 7932 7.3) of [size] entries, the prefix codes of [trees], into [map]: prefix-coded,
     * with runs of zeros, then perhaps move-to-front coded.
     */
    private fun readContextMap(map: IntArray, size: Int, trees: Int) {
        if (trees == 1) {
            map.fill(0, 0, size)
            return
        }
        val maxRunPrefix = if (bits(1) != 0) bits(4) + 1 else 0
        val codes = contextMapCodes
        codes.size = 0
        val alphabetSize = trees + maxRunPrefix
        val tree = readPrefixCode(codes, alphabetSize, alphabetSize)
        val table = codes.table
        var i = 0
        while (i < size) {
            val symbol = readSymbol(table, tree)
            if (symbol == 0) {
                map[i++] = 0
            } else if (symbol <= maxRunPrefix) {
                val run = (1 shl symbol) + bits(symbol)
                require(run <= size - i) { "Invalid context map" }
                map.fill(0, i, i + run)
                i += run
            } else {
                map[i++] = symbol - maxRunPrefix
            }
        }
        if (bits(1) != 0) {
            // The inverse move-to-front transform
            val mtf = IntArray(256) { it }
            for (j in 0 until size) {
                val index = map[j]
                val value = mtf[index]
                map[j] = value
                for (k in index downTo 1) mtf[k] = mtf[k - 1]
                mtf[0] = value
            }
        }
    }

    // ---- Block switches

    /** Decodes the next block type of [category] (RFC 7932 6). */
    private fun nextBlockType(category: Int): Int {
        val symbol = readSymbol(blockTypeCodes.table, blockTypeCodes.offsets[category])
        var type = when (symbol) {
            0 -> previousType[category]
            1 -> currentType[category] + 1
            else -> symbol - 2
        }
        if (type >= blockTypes[category]) type -= blockTypes[category]
        previousType[category] = currentType[category]
        currentType[category] = type
        return type
    }

    private fun readBlockLength(category: Int): Int {
        val code = readSymbol(blockCountCodes.table, blockCountCodes.offsets[category])
        return BLOCK_LENGTH_OFFSET[code] + bits(BLOCK_LENGTH_BITS[code])
    }

    private fun switchLiteralBlock() {
        val type = nextBlockType(LITERALS)
        literalBlockLength = readBlockLength(LITERALS)
        setLiteralBlockType(type)
    }

    private fun setLiteralBlockType(type: Int) {
        literalSlice = type shl 6
        literalTree = literalMap[literalSlice]
        trivialContext = literalTrivial[type]
        val mode = contextModes[type]
        literalOffset1 = CONTEXT_OFFSETS[2 * mode]
        literalOffset2 = CONTEXT_OFFSETS[2 * mode + 1]
    }

    private fun switchCommandBlock() {
        val type = nextBlockType(COMMANDS)
        commandBlockLength = readBlockLength(COMMANDS)
        commandTree = commandCodes.offsets[type]
    }

    private fun switchDistanceBlock() {
        val type = nextBlockType(DISTANCES)
        distanceBlockLength = readBlockLength(DISTANCES)
        distanceSlice = type shl 2
    }

    // ---- Commands

    /** Decodes the commands of a compressed meta-block of [length] bytes. */
    private fun commands(length: Int) {
        var remaining = length
        while (remaining > 0) {
            if (commandBlockLength == 0) switchCommandBlock()
            commandBlockLength--
            val command = readSymbol(commandCodes.table, commandTree)
            val insert = INSERT_LENGTHS[command]
            val insertLength = (insert ushr 5) + bits(insert and 31)
            val copy = COPY_LENGTHS[command]
            val copyLength = (copy ushr 5) + bits(copy and 31)
            require(insertLength <= remaining) { "Too many literals" }
            if (insertLength > 0) {
                literals(insertLength)
                remaining -= insertLength
                // The last command of a meta-block may end after its literals
                if (remaining == 0) break
            }

            // The distance: implicitly the last one, or a short code (from the last ones), a direct code, or with extra bits
            var code = 0
            val distance: Int
            if (command < 128) {
                distance = lastDistances[(distanceIndex - 1) and 3]
            } else {
                if (distanceBlockLength == 0) switchDistanceBlock()
                distanceBlockLength--
                val context = if (copyLength > 4) 3 else copyLength - 2
                code = readSymbol(distanceCodes.table, distanceMap[distanceSlice + context])
                if (code < NUM_SHORT_CODES) {
                    distance = lastDistances[(distanceIndex - 1 - SHORT_CODE_INDEX[code]) and 3] + SHORT_CODE_DELTA[code]
                    require(distance > 0) { "Invalid distance" }
                } else {
                    distance = distanceOffsets[code] + (bits(distanceExtraBits[code]) shl postfixBits)
                }
            }

            val maxDistance = if (outSize < maxBackwardDistance) outSize else maxBackwardDistance
            if (distance > maxDistance) {
                remaining -= dictionaryWord(copyLength, distance, maxDistance, remaining)
            } else {
                if (code != 0) {
                    lastDistances[distanceIndex and 3] = distance
                    distanceIndex++
                }
                require(copyLength <= remaining) { "Copy beyond the meta-block" }
                copy(distance, copyLength)
                remaining -= copyLength
            }
        }
    }

    /** Decodes [count] literals, with the prefix codes of their block types and contexts. */
    private fun literals(count: Int) {
        val o = out
        val table = literalCodes.table
        var op = outSize
        var left = count
        while (left > 0) {
            if (literalBlockLength == 0) switchLiteralBlock()
            val n = if (left < literalBlockLength) left else literalBlockLength
            literalBlockLength -= n
            left -= n
            val runEnd = op + n
            if (trivialContext) {
                val tree = literalTree
                while (op < runEnd) o[op++] = readSymbol(table, tree).toByte()
            } else {
                // The context of a literal, from the last 2 bytes
                val map = literalMap
                val slice = literalSlice
                val offset1 = literalOffset1
                val offset2 = literalOffset2
                var p1 = if (op > 0) o[op - 1].toInt() and 0xFF else 0
                var p2 = if (op > 1) o[op - 2].toInt() and 0xFF else 0
                while (op < runEnd) {
                    val tree = map[slice + (CONTEXT_LOOKUP[offset1 + p1] or CONTEXT_LOOKUP[offset2 + p2])]
                    p2 = p1
                    p1 = readSymbol(table, tree)
                    o[op++] = p1.toByte()
                }
            }
        }
        outSize = op
    }

    /** Copies [length] bytes from [distance] bytes back in the output. */
    private fun copy(distance: Int, length: Int) {
        val o = out
        var op = outSize
        val from = op - distance
        val copyEnd = op + length
        if (length <= 16) {
            // Byte by byte, which also repeats the period of the overlapping ones
            for (k in 0 until length) o[op + k] = o[from + k]
        } else if (distance >= length) {
            o.copyInto(o, op, from, from + length)
        } else if (distance == 1) {
            o.fill(o[from], op, copyEnd)
        } else {
            // Overlapping: the period of the match repeated, by copies of what is already there
            while (op < copyEnd) {
                val n = minOf(copyEnd - op, op - from)
                o.copyInto(o, op, from, from + n)
                op += n
            }
        }
        outSize = copyEnd
    }

    /**
     * Writes the word of the static dictionary of a backward reference of [length] bytes at [distance] beyond the
     * [maxDistance] of the output, with the transform of the reference; returns the number of bytes written.
     */
    private fun dictionaryWord(length: Int, distance: Int, maxDistance: Int, remaining: Int): Int {
        require(distance <= MAX_ALLOWED_DISTANCE && length >= BrotliDictionary.MIN_WORD_LENGTH && length <= BrotliDictionary.MAX_WORD_LENGTH) {
            "Invalid backward reference"
        }
        val id = distance - maxDistance - 1
        val indexBits = BrotliDictionary.NDBITS[length]
        val transform = id ushr indexBits
        require(transform < BrotliDictionary.TRANSFORM_COUNT) { "Invalid backward reference" }
        val n = BrotliDictionary.writeWord(out, outSize, length, id and ((1 shl indexBits) - 1), transform, remaining)
        require(n >= 0) { "Dictionary word beyond the meta-block" }
        if (n == 0) require(++emptyWords <= maxEmptyWords) { "Corrupt Brotli data" }
        outSize += n
        return n
    }

    private companion object {
        const val MAX_OUTPUT = Int.MAX_VALUE - 8
        const val MAX_ALLOWED_DISTANCE = 0x7FFFFFFC

        // The categories of the block types
        const val LITERALS = 0
        const val COMMANDS = 1
        const val DISTANCES = 2

        const val COMMAND_CODES = 704
        const val BLOCK_LENGTH_CODES = 26
        const val NUM_SHORT_CODES = 16

        /** The largest distance alphabet, of the large windows: 16 + 120 direct codes + (62 shl 4). */
        const val MAX_DISTANCE_ALPHABET = 1128

        const val CODE_LENGTH_CODES = 18

        /** The order of the code lengths of the code length code. */
        val CODE_LENGTH_ORDER = intArrayOf(1, 2, 3, 4, 0, 5, 17, 6, 16, 7, 8, 9, 10, 11, 12, 13, 14, 15)

        /** The static code of the code lengths of the code length code, indexed by the next 4 bits: (bits shl 16) or length. */
        val CODE_LENGTH_CODE_LENGTHS = intArrayOf(
            0x20000, 0x20004, 0x20003, 0x30002, 0x20000, 0x20004, 0x20003, 0x40001,
            0x20000, 0x20004, 0x20003, 0x30002, 0x20000, 0x20004, 0x20003, 0x40005,
        )

        val BLOCK_LENGTH_OFFSET = intArrayOf(
            1, 5, 9, 13, 17, 25, 33, 41, 49, 65, 81, 97, 113, 145, 177, 209, 241, 305, 369, 497, 753, 1265, 2289, 4337,
            8433, 16625,
        )
        val BLOCK_LENGTH_BITS = intArrayOf(2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 6, 6, 7, 8, 9, 10, 11, 12, 13, 24)

        val INSERT_LENGTH_OFFSET = intArrayOf(
            0, 1, 2, 3, 4, 5, 6, 8, 10, 14, 18, 26, 34, 50, 66, 98, 130, 194, 322, 578, 1090, 2114, 6210, 22594,
        )
        val INSERT_LENGTH_BITS = intArrayOf(0, 0, 0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 7, 8, 9, 10, 12, 14, 24)
        val COPY_LENGTH_OFFSET = intArrayOf(
            2, 3, 4, 5, 6, 7, 8, 9, 10, 12, 14, 18, 22, 30, 38, 54, 70, 102, 134, 198, 326, 582, 1094, 2118,
        )
        val COPY_LENGTH_BITS = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 7, 8, 9, 10, 24)

        /** The first insert and copy length codes of the 11 cells of 64 commands (the first 2 with the last distance). */
        val CELL_INSERT = intArrayOf(0, 0, 0, 0, 8, 8, 0, 16, 8, 16, 16)
        val CELL_COPY = intArrayOf(0, 8, 0, 8, 0, 8, 16, 0, 16, 8, 16)

        /** The insert length of each command: the offset shl 5 or the number of extra bits. */
        val INSERT_LENGTHS = IntArray(COMMAND_CODES) {
            val code = CELL_INSERT[it ushr 6] + ((it ushr 3) and 7)
            (INSERT_LENGTH_OFFSET[code] shl 5) or INSERT_LENGTH_BITS[code]
        }

        /** The copy length of each command: the offset shl 5 or the number of extra bits. */
        val COPY_LENGTHS = IntArray(COMMAND_CODES) {
            val code = CELL_COPY[it ushr 6] + (it and 7)
            (COPY_LENGTH_OFFSET[code] shl 5) or COPY_LENGTH_BITS[code]
        }

        /** The distance short codes: the last distance (0) or one before, plus a delta. */
        val SHORT_CODE_INDEX = intArrayOf(0, 1, 2, 3, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1)
        val SHORT_CODE_DELTA = intArrayOf(0, 0, 0, 0, -1, 1, -2, 2, -3, 3, -1, 1, -2, 2, -3, 3)

        /** The UTF8 context of the last byte (Lut0 in RFC 7932 7.1): the classes of the ASCII bytes. */
        val UTF8_LAST = intArrayOf(
            0, 0, 0, 0, 0, 0, 0, 0, 0, 4, 4, 0, 0, 4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            8, 12, 16, 12, 12, 20, 12, 16, 24, 28, 12, 12, 32, 12, 36, 12, 44, 44, 44, 44, 44, 44, 44, 44, 44, 44, 32, 32, 24, 40, 28, 12,
            12, 48, 52, 52, 52, 48, 52, 52, 52, 48, 52, 52, 52, 52, 52, 48, 52, 52, 52, 52, 52, 48, 52, 52, 52, 52, 52, 24, 12, 28, 12, 12,
            12, 56, 60, 60, 60, 56, 60, 60, 60, 56, 60, 60, 60, 60, 60, 56, 60, 60, 60, 60, 60, 56, 60, 60, 60, 60, 60, 24, 12, 28, 12, 0,
        )

        /** The UTF8 context of the second last byte (Lut1). */
        val UTF8_SECOND_LAST = intArrayOf(
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            0, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1, 1, 1, 1, 1,
            1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1, 1, 1, 1,
            1, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 1, 1, 1, 1, 0,
        )

        /** The Signed context class of a byte (Lut2): 0, then by ranges of the byte as a signed value. */
        fun signedClass(b: Int): Int = when {
            b == 0 -> 0
            b < 16 -> 1
            b < 64 -> 2
            b < 128 -> 3
            b < 192 -> 4
            b < 240 -> 5
            b < 255 -> 6
            else -> 7
        }

        /**
         * The contexts of the literals: CONTEXT_LOOKUP[offset1 + last byte] or CONTEXT_LOOKUP[offset2 + second last],
         * with the 2 offsets of [CONTEXT_OFFSETS] for each mode (LSB6, MSB6, UTF8, Signed).
         */
        val CONTEXT_LOOKUP = IntArray(2048).also { t ->
            for (b in 0 until 256) {
                t[b] = if (b < 128) UTF8_LAST[b] else if (b < 192) b and 1 else 2 + (b and 1)
                t[256 + b] = if (b < 128) UTF8_SECOND_LAST[b] else if (b < 224) 0 else 2
                t[512 + b] = signedClass(b)
                t[768 + b] = signedClass(b) shl 3
                t[1024 + b] = b and 63
                t[1280 + b] = b ushr 2
                // From 1536: zeros, for the second last byte in the modes LSB6 and MSB6
            }
        }
        val CONTEXT_OFFSETS = intArrayOf(1024, 1536, 1280, 1536, 0, 256, 768, 512)
    }
}
