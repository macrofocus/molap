/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * Written after C-Blosc, Copyright (c) 2009-2018 Francesc Alted, Copyright (c) 2019-present Blosc Development Team (BSD
 * licence), and FastLZ, Copyright (C) 2005-2020 Ariya Hidayat (MIT licence):
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.compression

/**
 * Decompresses the buffers of Blosc 1 (c-blosc, the meta-compressor of numcodecs and Zarr): a header of 16 bytes, then
 * the blocks, each compressed by blosclz, LZ4 (and LZ4HC), Snappy, zlib or zstd, in one stream or in one stream per
 * byte of the type ("split"), after a byte shuffle or a bit shuffle of the elements, which is undone here.
 *
 * Header: version, version of the codec, flags, size of the type, then little-endian int32s: the size decompressed,
 * the size of the blocks, the size compressed. Flags: 0x01 byte shuffle, 0x02 stored as is (memcpy), 0x04 bit shuffle,
 * 0x10 blocks not split, bits 5 to 7 the codec. Then, unless stored as is, the offsets of the blocks (int32s), and each
 * block as its streams, each an int32 size followed by its bytes (stored as is when that size is the decompressed one).
 */
object Blosc {
    private const val HEADER = 16
    private const val DOSHUFFLE = 0x01
    private const val MEMCPYED = 0x02
    private const val DOBITSHUFFLE = 0x04
    private const val DONT_SPLIT = 0x10
    private const val MAX_SPLITS = 16
    private const val MIN_BUFFERSIZE = 128

    private const val BLOSCLZ = 0
    private const val LZ4 = 1
    private const val SNAPPY = 2
    private const val ZLIB = 3
    private const val ZSTD = 4

    /** The size of the buffer in bytes[offset, ...] once decompressed, from its header. */
    fun decompressedSize(bytes: ByteArray, offset: Int = 0): Int = int(bytes, offset + 4)

    /** Decompresses the Blosc buffer in bytes[offset, offset + length). */
    fun decompress(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): ByteArray {
        require(offset >= 0 && length >= HEADER && offset <= bytes.size - length) { "Not a Blosc buffer: $length bytes" }
        val version = bytes[offset].toInt() and 0xff
        val flags = bytes[offset + 2].toInt() and 0xff
        val typesize = maxOf(1, bytes[offset + 3].toInt() and 0xff)
        val nbytes = int(bytes, offset + 4)
        val blocksize = int(bytes, offset + 8)
        val cbytes = int(bytes, offset + 12)
        require(nbytes >= 0 && cbytes in HEADER..length) { "Corrupt Blosc header: $nbytes bytes, $cbytes compressed of $length" }
        val out = ByteArray(nbytes)
        if (nbytes == 0) return out
        if (flags and MEMCPYED != 0) {
            require(HEADER + nbytes <= length) { "Corrupt Blosc buffer: $nbytes bytes stored in $length" }
            bytes.copyInto(out, 0, offset + HEADER, offset + HEADER + nbytes)
            return out
        }
        require(blocksize > 0) { "Corrupt Blosc header: blocks of $blocksize bytes" }
        val codec = (flags ushr 5) and 0x7
        val nblocks = (nbytes + blocksize - 1) / blocksize
        val leftover = nbytes % blocksize
        val shuffle = flags and DOSHUFFLE != 0 && typesize > 1
        val dontSplit = flags and DONT_SPLIT != 0
        val tmp = ByteArray(blocksize)
        val tmp2 = ByteArray(blocksize)
        for (block in 0 until nblocks) {
            val isLeftover = block == nblocks - 1 && leftover > 0
            val bsize = if (isLeftover) leftover else blocksize
            val bitshuffle = flags and DOBITSHUFFLE != 0 && bsize >= typesize
            var src = offset + int(bytes, offset + HEADER + 4 * block)
            val nsplits = if (!dontSplit && typesize <= MAX_SPLITS && bsize / typesize >= MIN_BUFFERSIZE && !isLeftover) typesize else 1
            val neblock = bsize / nsplits
            val transformed = shuffle || bitshuffle
            val target = if (transformed) tmp else out
            var at = if (transformed) 0 else block * blocksize
            for (split in 0 until nsplits) {
                val csize = int(bytes, src)
                src += 4
                require(csize >= 0 && src + csize <= offset + length) { "Corrupt Blosc block $block" }
                if (csize == neblock) {
                    bytes.copyInto(target, at, src, src + csize)
                } else {
                    val decoded = when (codec) {
                        BLOSCLZ -> blosclz(bytes, src, csize, neblock)
                        LZ4 -> Lz4.decompressBlock(bytes, src, csize, neblock)
                        SNAPPY -> Snappy.decompress(bytes, src, csize)
                        ZLIB -> Inflate.inflateRaw(bytes, src + 2, csize - 2, neblock)
                        ZSTD -> Zstd.decompress(bytes, src, csize, neblock)
                        else -> throw IllegalArgumentException("Blosc codec $codec is not supported")
                    }
                    require(decoded.size == neblock) { "Blosc block $block: ${decoded.size} bytes decompressed, $neblock expected" }
                    decoded.copyInto(target, at)
                }
                src += csize
                at += neblock
            }
            if (shuffle) {
                unshuffle(typesize, bsize, tmp, out, block * blocksize)
            } else if (bitshuffle) {
                bitunshuffle(typesize, bsize, tmp, out, block * blocksize, tmp2, version)
            }
        }
        return out
    }

    /** Undoes the byte shuffle of [size] bytes of [src] (all the first bytes of the elements, then the seconds...). */
    fun unshuffle(typesize: Int, size: Int, src: ByteArray, dest: ByteArray, destOffset: Int, srcOffset: Int = 0) {
        val elements = size / typesize
        for (i in 0 until elements) {
            val d = destOffset + i * typesize
            for (j in 0 until typesize) dest[d + j] = src[srcOffset + j * elements + i]
        }
        val rest = size - elements * typesize
        src.copyInto(dest, destOffset + size - rest, srcOffset + size - rest, srcOffset + size)
    }

    /**
     * Undoes the bit shuffle of the bitshuffle library (bshuf_untrans_bit_elem) on the elements of [size] bytes: in
     * format 2 only when their number is a multiple of 8 (else they are stored as is), from format 3 on on the multiple
     * of 8 below it, the remaining bytes as is.
     */
    private fun bitunshuffle(typesize: Int, size: Int, src: ByteArray, dest: ByteArray, destOffset: Int, tmp: ByteArray, version: Int) {
        var elements = size / typesize
        if (version <= 2) {
            if (elements % 8 != 0) {
                src.copyInto(dest, destOffset, 0, size)
                return
            }
        } else {
            elements -= elements % 8
        }
        if (elements > 0) {
            transByteBitrow(src, tmp, elements, typesize)
            shuffleBitEightelem(tmp, dest, destOffset, elements, typesize)
        }
        val done = elements * typesize
        src.copyInto(dest, destOffset + done, done, size)
    }

    /** bshuf_trans_byte_bitrow: the rows of bits (8 per byte of the type) back to their elements' bytes. */
    private fun transByteBitrow(src: ByteArray, dest: ByteArray, elements: Int, typesize: Int) {
        val rowBytes = elements / 8
        for (ii in 0 until 8) {
            for (jj in 0 until typesize) {
                val from = (jj * 8 + ii) * rowBytes
                for (kk in 0 until rowBytes) dest[kk * typesize * 8 + jj * 8 + ii] = src[from + kk]
            }
        }
    }

    /** bshuf_shuffle_bit_eightelem: transposes the 8x8 bit matrices back into eight elements each. */
    private fun shuffleBitEightelem(src: ByteArray, dest: ByteArray, destOffset: Int, elements: Int, typesize: Int) {
        val nbyte = typesize * elements
        var jj = 0
        while (jj < 8 * typesize) {
            var ii = 0
            while (ii + 8 * typesize - 1 < nbyte) {
                var x = long(src, ii + jj)
                var t = (x xor (x ushr 7)) and 0x00AA00AA00AA00AAL
                x = x xor t xor (t shl 7)
                t = (x xor (x ushr 14)) and 0x0000CCCC0000CCCCL
                x = x xor t xor (t shl 14)
                t = (x xor (x ushr 28)) and 0x00000000F0F0F0F0L
                x = x xor t xor (t shl 28)
                for (kk in 0 until 8) {
                    dest[destOffset + ii + jj / 8 + kk * typesize] = x.toByte()
                    x = x ushr 8
                }
                ii += 8 * typesize
            }
            jj += 8
        }
    }

    /**
     * The codec of Blosc derived from FastLZ (level 2): literal runs (a control byte below 32: that many plus one bytes)
     * and matches (length in its 3 high bits, extended by bytes of 255; distance in its 5 low bits and the next byte,
     * extended by two bytes beyond 8191).
     */
    private fun blosclz(bytes: ByteArray, offset: Int, length: Int, size: Int): ByteArray {
        val out = ByteArray(size)
        if (length == 0) return out
        val maxDistance = 8191
        var ip = offset
        val ipLimit = offset + length
        var op = 0
        var ctrl = bytes[ip++].toInt() and 31
        while (true) {
            if (ctrl >= 32) {
                var len = (ctrl ushr 5) - 1
                var ofs = (ctrl and 31) shl 8
                if (len == 6) {
                    var code: Int
                    do {
                        require(ip + 1 < ipLimit) { "Corrupt blosclz stream" }
                        code = bytes[ip++].toInt() and 0xff
                        len += code
                    } while (code == 255)
                } else {
                    require(ip + 1 < ipLimit) { "Corrupt blosclz stream" }
                }
                val code = bytes[ip++].toInt() and 0xff
                len += 3
                var ref = op - ofs - code
                if (code == 255 && ofs == (31 shl 8)) {
                    require(ip + 1 < ipLimit) { "Corrupt blosclz stream" }
                    ofs = (bytes[ip++].toInt() and 0xff) shl 8
                    ofs += bytes[ip++].toInt() and 0xff
                    ref = op - ofs - maxDistance
                }
                ref--
                require(op + len <= size && ref >= 0) { "Corrupt blosclz stream: match out of bounds" }
                // Byte by byte: the source may overlap what is written (a run when it starts one byte back)
                for (k in 0 until len) out[op + k] = out[ref + k]
                op += len
                if (ip >= ipLimit) break
                ctrl = bytes[ip++].toInt() and 0xff
            } else {
                val run = ctrl + 1
                require(op + run <= size && ip + run <= ipLimit) { "Corrupt blosclz stream: literal out of bounds" }
                bytes.copyInto(out, op, ip, ip + run)
                op += run
                ip += run
                if (ip >= ipLimit) break
                ctrl = bytes[ip++].toInt() and 0xff
            }
        }
        require(op == size) { "blosclz stream of $op bytes, $size expected" }
        return out
    }

    private fun int(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8) or
            ((bytes[at + 2].toInt() and 0xff) shl 16) or ((bytes[at + 3].toInt() and 0xff) shl 24)

    private fun long(bytes: ByteArray, at: Int): Long =
        (int(bytes, at).toLong() and 0xffffffffL) or (int(bytes, at + 4).toLong() shl 32)
}
