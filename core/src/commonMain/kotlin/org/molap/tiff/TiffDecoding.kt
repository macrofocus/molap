/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.tiff

import org.molap.compression.Inflate
import org.molap.compression.Zstd

/** The bytes of a block of [size] bytes stored with [compression] (one that [TiffCompression.isSupported]). */
internal fun decompress(stored: ByteArray, compression: Int, size: Int): ByteArray = when (compression) {
    TiffCompression.NONE -> stored
    // zlib: a header of 2 bytes before the DEFLATE data, an Adler-32 after it
    TiffCompression.ADOBE_DEFLATE, TiffCompression.DEFLATE -> {
        require(stored.size >= 2) { "A DEFLATE block of ${stored.size} bytes" }
        Inflate.inflateRaw(stored, 2, stored.size - 2, size)
    }
    TiffCompression.LZW -> lzw(stored, size)
    TiffCompression.PACKBITS -> packBits(stored, size)
    TiffCompression.ZSTD -> Zstd.decompress(stored, 0, stored.size, size)
    else -> throw UnsupportedTiffException("TIFF compression ${TiffCompression.name(compression)}")
}

/**
 * The sample at [p] of a block, of [size] bytes: most significant byte first when [msbFirst] (a big-endian file, or
 * the bytes put back in order by the floating-point predictor), else least significant first. [format]: 1 unsigned
 * integers (4, undefined, read as such), 2 signed integers, 3 floats (of 16, 32 or 64 bits).
 */
internal fun sampleAt(block: ByteArray, p: Int, size: Int, format: Int, msbFirst: Boolean): Double {
    var raw = 0L
    for (k in 0 until size) {
        val b = block[p + k].toLong() and 0xFF
        raw = if (msbFirst) (raw shl 8) or b else raw or (b shl (8 * k))
    }
    return when {
        format == 3 && size == 4 -> Float.fromBits(raw.toInt()).toDouble()
        format == 3 && size == 8 -> Double.fromBits(raw)
        format == 3 && size == 2 -> halfToDouble(raw.toInt())
        format == 2 -> (raw shl (64 - 8 * size) shr (64 - 8 * size)).toDouble()
        else -> raw.toDouble()
    }
}

/** A float of 16 bits (IEEE 754 half precision). */
private fun halfToDouble(half: Int): Double {
    val sign = if ((half ushr 15) and 1 == 1) -1.0 else 1.0
    val exponent = (half ushr 10) and 0x1f
    val mantissa = half and 0x3ff
    return sign * when (exponent) {
        0 -> mantissa / 1024.0 / 16384.0
        31 -> if (mantissa == 0) Double.POSITIVE_INFINITY else Double.NaN
        else -> (1 + mantissa / 1024.0) * pow2(exponent - 15)
    }
}

private fun pow2(e: Int): Double {
    var v = 1.0
    if (e >= 0) repeat(e) { v *= 2 } else repeat(-e) { v /= 2 }
    return v
}

/**
 * Undoes the predictor of a block of [width] pixels × [rows] in place (of [perPixel] samples of [size] bytes each):
 * 2 the differences of the samples along a row (added back in the byte order of the file, [littleEndian]), 3 those of
 * the bytes of floats (the bytes then put back as samples, the most significant first).
 */
internal fun unpredict(block: ByteArray, predictor: Int, width: Int, rows: Int, perPixel: Int, size: Int, littleEndian: Boolean) {
    val rowBytes = width * perPixel * size
    when (predictor) {
        1 -> {}
        2 -> for (r in 0 until rows) {
            val base = r * rowBytes
            for (i in perPixel until width * perPixel) {
                val p = base + i * size
                val q = p - perPixel * size
                // add the previous sample, in the byte order of the file
                var carry = 0
                for (k in 0 until size) {
                    val j = if (littleEndian) k else size - 1 - k
                    val s = (block[p + j].toInt() and 0xFF) + (block[q + j].toInt() and 0xFF) + carry
                    block[p + j] = s.toByte()
                    carry = s shr 8
                }
            }
        }
        3 -> {
            val row = ByteArray(rowBytes)
            for (r in 0 until rows) {
                val base = r * rowBytes
                for (i in perPixel until rowBytes) block[base + i] = (block[base + i] + block[base + i - perPixel]).toByte()
                // the bytes in planes, the most significant first: back to samples, most significant byte first
                val count = width * perPixel
                for (c in 0 until count) for (k in 0 until size) row[c * size + k] = block[base + k * count + c]
                row.copyInto(block, base)
            }
        }
        else -> throw UnsupportedTiffException("TIFF predictor $predictor")
    }
}

/** TIFF's LZW: codes of 9 to 12 bits, most significant bit first, 256 to clear, 257 to end, widening one code early. */
internal fun lzw(input: ByteArray, size: Int): ByteArray {
    val out = ByteArray(size)
    var n = 0
    val prefix = IntArray(4096)
    val suffix = ByteArray(4096)
    val lengths = IntArray(4096)
    for (i in 0 until 256) { suffix[i] = i.toByte(); lengths[i] = 1 }
    var next = 258
    var width = 9
    var bitBuffer = 0L
    var bitCount = 0
    var position = 0
    val end = input.size
    var previous = -1
    val stack = ByteArray(4096)
    fun emit(code: Int): Byte {
        var c = code
        var k = lengths[code]
        while (k > 0) { stack[--k] = suffix[c]; c = prefix[c] }
        val first = stack[0]
        for (i in 0 until lengths[code]) if (n < size) out[n++] = stack[i]
        return first
    }
    while (true) {
        while (bitCount < width && position < end) {
            bitBuffer = (bitBuffer shl 8) or (input[position++].toLong() and 0xFF)
            bitCount += 8
        }
        if (bitCount < width) break
        val code = ((bitBuffer shr (bitCount - width)) and ((1L shl width) - 1)).toInt()
        bitCount -= width
        if (code == 257) break
        if (code == 256) {
            next = 258; width = 9; previous = -1
            continue
        }
        if (previous == -1) {
            emit(code)
            previous = code
            continue
        }
        val first: Byte = if (code < next) emit(code) else {
            // the code being defined: the previous string and its first byte
            val f = emit(previous)
            if (n < size) out[n++] = f
            f
        }
        if (next < 4096) {
            prefix[next] = previous
            suffix[next] = first
            lengths[next] = lengths[previous] + 1
            next++
        }
        previous = code
        if (next + 1 >= (1 shl width) && width < 12) width++
    }
    return out
}

/** PackBits: a header n, then n + 1 bytes as they are (n of 0 to 127), or the next byte 1 - n times (n of -127 to -1). */
internal fun packBits(input: ByteArray, size: Int): ByteArray {
    val out = ByteArray(size)
    var n = 0
    var i = 0
    while (i < input.size && n < size) {
        val header = input[i++].toInt()
        when {
            header >= 0 -> {
                val count = minOf(header + 1, size - n, input.size - i)
                input.copyInto(out, n, i, i + count)
                n += count
                i += header + 1
            }
            header != -128 -> {
                if (i >= input.size) break
                val b = input[i++]
                val count = minOf(1 - header, size - n)
                out.fill(b, n, n + count)
                n += count
            }
        }
    }
    return if (n == size) out else out.copyOf(n)
}
