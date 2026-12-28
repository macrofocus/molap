/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.tiff

import org.molap.io.ByteArraySource
import org.molap.io.RandomAccessSource
import org.molap.io.readRanges
import org.molap.io.runNow
import org.molap.platform.sharedLazy

/**
 * A TIFF that is valid but holds what the reader does not decode (JPEG, WebP, LERC, complex numbers…).
 *
 * @author Luc Girardin
 */
class UnsupportedTiffException(message: String) : IllegalArgumentException(message)

/**
 * A TIFF file, classic or BigTIFF, of either byte order, read through a [RandomAccessSource] (a file, an array, an
 * entry of a zip, a document on a web server read by ranges): its [images] (its directories, IFDs: in a GeoTIFF the
 * image, then its overviews and masks), their tags, and the samples of any window of them ([TiffImage.read]).
 *
 * Only what is needed is read: the beginning of the file once ([HEADER_BYTES], where a Cloud Optimized GeoTIFF keeps
 * its directories and their tags), the values of the tags beyond it, then the blocks (tiles or strips) a window
 * touches, those close to each other in one read.
 *
 * @author Luc Girardin
 */
class TiffReader private constructor(private val file: TiffFile, val images: List<TiffImage>) : AutoCloseable {
    /** Whether the numbers of the file are little-endian ("II"), else big-endian ("MM"). */
    val littleEndian: Boolean get() = file.littleEndian

    /** Whether the file is a BigTIFF (offsets of 64 bits). */
    val isBigTiff: Boolean get() = file.big

    override fun close() = file.source.close()

    companion object {
        /** The bytes read at once from the beginning of the file. */
        const val HEADER_BYTES: Int = 64 shl 10

        /** The most directories read, against a chain of directories that loops through different offsets. */
        private const val MAX_IMAGES = 10_000

        /** Reads the header and the directories of the TIFF of [source], with the values of all their tags. */
        suspend fun open(source: RandomAccessSource): TiffReader {
            val size = source.size
            require(size >= 8) { "Not a TIFF: $size bytes" }
            val head = source.read(0, minOf(size, HEADER_BYTES.toLong()).toInt())
            require(head.size >= 8) { "Not a TIFF: ${head.size} bytes" }
            val littleEndian = when {
                head[0] == 'I'.code.toByte() && head[1] == 'I'.code.toByte() -> true
                head[0] == 'M'.code.toByte() && head[1] == 'M'.code.toByte() -> false
                else -> throw IllegalArgumentException("Not a TIFF: no byte order")
            }
            val order = ByteOrder(littleEndian)
            val big = when (val version = order.u16(head, 2)) {
                42 -> false
                43 -> true
                else -> throw IllegalArgumentException("Not a TIFF: version $version")
            }
            val file = TiffFile(source, littleEndian, big, head)
            if (big) {
                require(head.size >= 16 && order.u16(head, 4) == 8) { "Not a BigTIFF: offsets of ${order.u16(head, 4)} bytes" }
            }
            var offset = if (big) order.u64(head, 8) else order.u32(head, 4)
            val images = ArrayList<TiffImage>()
            val seen = HashSet<Long>()
            while (offset != 0L && seen.add(offset)) {
                require(images.size < MAX_IMAGES) { "A TIFF of more than $MAX_IMAGES images" }
                val (image, next) = file.directory(offset)
                images += image
                offset = next
            }
            return TiffReader(file, images)
        }

        /** The TIFF of [bytes]: its directories read at once, its samples with [TiffImage.readNow]. */
        fun parse(bytes: ByteArray): TiffReader = runNow { open(ByteArraySource(bytes)) }
    }
}

/**
 * An image of a TIFF (a directory, IFD): its tags, and its samples ([read]). The values of every tag are read when the
 * file is opened.
 *
 * @author Luc Girardin
 */
class TiffImage internal constructor(private val file: TiffFile, private val entries: Map<Int, TiffEntry>) {
    /** The tags of the image. */
    val tags: Set<Int> get() = entries.keys

    /** Whether the image has the [tag]. */
    fun has(tag: Int): Boolean = tag in entries

    /** The values of [tag] as numbers (rationals divided), null without it. */
    fun doubles(tag: Int): DoubleArray? = entries[tag]?.let { e -> DoubleArray(e.count) { file.order.number(e, it) } }

    /** The values of [tag] as integers (exact for the integer types), null without it. */
    fun longs(tag: Int): LongArray? = entries[tag]?.let { e -> LongArray(e.count) { file.order.integer(e, it) } }

    /** The values of [tag] as integers, those beyond the range of an Int brought to its limits. */
    fun ints(tag: Int): IntArray? = longs(tag)?.let { values -> IntArray(values.size) { saturated(values[it]) } }

    /** The first value of [tag], null without it. */
    fun int(tag: Int): Int? = entries[tag]?.takeIf { it.count > 0 }?.let { saturated(file.order.integer(it, 0)) }

    /** The text of [tag] (ASCII), without its terminating NULs; null without it. */
    fun string(tag: Int): String? = entries[tag]?.bytes?.decodeToString()?.trimEnd('\u0000')

    /** The width of the image, in pixels. */
    val width: Int get() = int(TiffTags.IMAGE_WIDTH) ?: throw IllegalArgumentException("A TIFF image without a width")

    /** The height of the image, in pixels. */
    val height: Int get() = int(TiffTags.IMAGE_LENGTH) ?: throw IllegalArgumentException("A TIFF image without a height")

    /** The number of bands. */
    val samplesPerPixel: Int get() = int(TiffTags.SAMPLES_PER_PIXEL) ?: 1

    /**
     * The bits of a sample (of the first band: the reader needs them all the same): 8, 16, 32 or 64; or 1, 2 or 4 for
     * unsigned integers packed in bytes (a mask of GDAL: 1), each row starting at a byte.
     */
    val bitsPerSample: Int get() = int(TiffTags.BITS_PER_SAMPLE) ?: 1

    /** 1 unsigned integers, 2 signed integers, 3 floats (of the first band). */
    val sampleFormat: Int get() = int(TiffTags.SAMPLE_FORMAT) ?: 1

    /** The value of the Compression tag, one of [TiffCompression]. */
    val compression: Int get() = int(TiffTags.COMPRESSION) ?: TiffCompression.NONE

    /** 1 none, 2 horizontal differences, 3 floating point. */
    val predictor: Int get() = int(TiffTags.PREDICTOR) ?: 1

    /** 1 the bands interleaved in each pixel, 2 a band after the other. */
    val planarConfiguration: Int get() = int(TiffTags.PLANAR_CONFIGURATION) ?: 1

    /** 0 or 1 grey levels, 2 RGB, 3 a palette, 4 a transparency mask, 6 YCbCr…; null when the image does not say. */
    val photometricInterpretation: Int? get() = int(TiffTags.PHOTOMETRIC_INTERPRETATION)

    /** Whether the image is a reduced resolution of another (an overview of a GeoTIFF). */
    val isReducedResolution: Boolean get() = ((int(TiffTags.NEW_SUBFILE_TYPE) ?: 0) and 1) != 0

    /** Whether the image is a transparency mask (of the image before it, in a GeoTIFF). */
    val isMask: Boolean get() = ((int(TiffTags.NEW_SUBFILE_TYPE) ?: 0) and 4) != 0

    /** Whether the image is cut into tiles, else into strips of rows. */
    val isTiled: Boolean get() = has(TiffTags.TILE_WIDTH)

    /** The width of a tile, or of the image when it is cut into strips. */
    val blockWidth: Int get() = if (isTiled) int(TiffTags.TILE_WIDTH)!! else width

    /** The height of a tile, or the rows of a strip. */
    val blockHeight: Int get() = if (isTiled) {
        int(TiffTags.TILE_LENGTH) ?: throw IllegalArgumentException("A tiled TIFF image without the height of its tiles")
    } else {
        // 2^32 - 1, the default: a single strip
        longs(TiffTags.ROWS_PER_STRIP)?.firstOrNull()?.coerceIn(1L, height.toLong())?.toInt() ?: height
    }

    /** The value of the pixels that have none (GDAL_NODATA), null when the image does not say. */
    val noData: Double? get() = string(TiffTags.GDAL_NODATA)?.trim()?.let { text ->
        when (text.lowercase()) {
            "nan" -> Double.NaN
            "inf", "+inf" -> Double.POSITIVE_INFINITY
            "-inf" -> Double.NEGATIVE_INFINITY
            else -> text.toDoubleOrNull()
        }
    }

    /** The items of the GDAL metadata of the image (its GDAL_METADATA tag), empty without it. */
    val gdalMetadata: List<GdalMetadataItem> by sharedLazy { parseGdalMetadata(string(TiffTags.GDAL_METADATA) ?: "") }

    /**
     * The GeoKeys of the image (its GeoKeyDirectory): each an Int (most of them: codes), an IntArray, a DoubleArray
     * (from the GeoDoubleParams) or a String (from the GeoAsciiParams, without its terminating "|"). Empty when the
     * image is not georeferenced.
     */
    val geoKeys: Map<Int, Any> by sharedLazy { parseGeoKeys() }

    /** The GeoKey [key] when it is a single number (a code), null otherwise. */
    fun geoKey(key: Int): Int? = geoKeys[key] as? Int

    private fun parseGeoKeys(): Map<Int, Any> {
        val directory = ints(TiffTags.GEO_KEY_DIRECTORY) ?: return emptyMap()
        if (directory.size < 4) return emptyMap()
        val doubles by sharedLazy { doubles(TiffTags.GEO_DOUBLE_PARAMS) }
        val ascii by sharedLazy { string(TiffTags.GEO_ASCII_PARAMS) }
        val keys = LinkedHashMap<Int, Any>()
        val count = minOf(directory[3], (directory.size - 4) / 4)
        for (k in 0 until count) {
            val at = 4 + 4 * k
            val key = directory[at]
            val location = directory[at + 1]
            val n = directory[at + 2]
            val value = directory[at + 3]
            when (location) {
                0 -> keys[key] = value
                TiffTags.GEO_KEY_DIRECTORY -> if (value >= 0 && value + n <= directory.size) keys[key] = directory.copyOfRange(value, value + n)
                TiffTags.GEO_DOUBLE_PARAMS -> doubles?.let { d -> if (value >= 0 && value + n <= d.size) keys[key] = d.copyOfRange(value, value + n) }
                TiffTags.GEO_ASCII_PARAMS -> ascii?.let { a -> if (value >= 0 && value + n <= a.length) keys[key] = a.substring(value, value + n).trimEnd('|', '\u0000') }
            }
        }
        return keys
    }

    /**
     * The samples of the [bands] (0 the first) in the window of [width] × [height] pixels from column [x] and row [y],
     * each band a row-major array (rows from the top). Only the blocks the window touches are read; a block the file
     * does not hold (a sparse GeoTIFF: offset and size 0) gives [noData], else 0, as GDAL does.
     *
     * @throws UnsupportedTiffException for a compression or a kind of sample the reader does not decode
     */
    suspend fun read(
        bands: IntArray = IntArray(samplesPerPixel) { it },
        x: Int = 0,
        y: Int = 0,
        width: Int = this.width - x,
        height: Int = this.height - y,
    ): Array<DoubleArray> {
        val imageWidth = this.width
        val imageHeight = this.height
        require(x >= 0 && y >= 0 && width >= 0 && height >= 0 && x + width <= imageWidth && y + height <= imageHeight) {
            "The window of $width x $height pixels at $x, $y is not within the image of $imageWidth x $imageHeight"
        }
        val samples = samplesPerPixel
        require(bands.all { it in 0 until samples }) { "The image has $samples bands, not ${bands.joinToString()}" }
        val layout = layout()
        val result = Array(bands.size) { DoubleArray(width * height) }
        if (width == 0 || height == 0 || bands.isEmpty()) return result

        val fill = noData ?: 0.0
        val bw = layout.blockWidth
        val bh = layout.blockHeight
        val planes = if (layout.planar) bands.distinct() else listOf(0)
        for (by in y / bh..(y + height - 1) / bh) {
            // the blocks of this row of blocks the window touches, in each plane, read together
            val blocks = ArrayList<IntArray>()
            for (plane in planes) for (bx in x / bw..(x + width - 1) / bw) {
                val index = (if (layout.planar) plane * layout.across * layout.down else 0) + by * layout.across + bx
                require(index < layout.offsets.size && index < layout.counts.size) { "The TIFF image lacks block $index" }
                blocks += intArrayOf(plane, bx, index)
            }
            val stored = blocks.filter { layout.counts[it[2]] > 0 && layout.offsets[it[2]] > 0 }
            for (b in stored) {
                val offset = layout.offsets[b[2]]
                val count = layout.counts[b[2]]
                require(count <= Int.MAX_VALUE && offset + count <= file.source.size) { "A TIFF block beyond the end of the file" }
            }
            val bytes = file.source.readRanges(stored.map { layout.offsets[it[2]] to layout.counts[it[2]].toInt() })
            val read = HashMap<Int, ByteArray>()
            for ((k, b) in stored.withIndex()) read[b[2]] = bytes[k]

            // a strip at the bottom holds only the rows left
            val rowsHere = if (isTiled) bh else minOf(bh, imageHeight - by * bh)
            val top = maxOf(y, by * bh)
            val bottom = minOf(y + height, by * bh + rowsHere)
            for ((plane, bx, index) in blocks.map { Triple(it[0], it[1], it[2]) }) {
                val left = maxOf(x, bx * bw)
                val right = minOf(x + width, (bx + 1) * bw)
                val raw = read[index]
                if (raw == null) {
                    for (w in bands.indices) {
                        if (layout.planar && bands[w] != plane) continue
                        for (row in top until bottom) result[w].fill(fill, (row - y) * width + left - x, (row - y) * width + right - x)
                    }
                    continue
                }
                if (raw.size.toLong() != layout.counts[index]) throw IllegalArgumentException("A TIFF block beyond the end of the file")
                val size = layout.rowBytes * rowsHere
                val block = decompress(raw, layout.compression, size)
                require(block.size >= size) { "A TIFF block of ${block.size} bytes, not $size" }
                unpredict(block, layout.predictor, bw, rowsHere, layout.perBlock, layout.sampleBytes, file.littleEndian)
                for (w in bands.indices) {
                    if (layout.planar && bands[w] != plane) continue
                    val sample = if (layout.planar) 0 else bands[w]
                    val out = result[w]
                    for (row in top until bottom) {
                        val r = row - by * bh
                        var o = (row - y) * width + left - x
                        if (layout.bits < 8) {
                            // Packed, the first sample in the most significant bits of its byte
                            val ones = (1 shl layout.bits) - 1
                            for (column in left until right) {
                                val bit = ((column - bx * bw) * layout.perBlock + sample) * layout.bits
                                val byte = block[r * layout.rowBytes + bit / 8].toInt() and 0xFF
                                out[o++] = ((byte shr (8 - layout.bits - bit % 8)) and ones).toDouble()
                            }
                            continue
                        }
                        for (column in left until right) {
                            val p = ((r * bw + column - bx * bw) * layout.perBlock + sample) * layout.sampleBytes
                            out[o++] = sampleAt(block, p, layout.sampleBytes, layout.format, layout.predictor == 3 || !file.littleEndian)
                        }
                    }
                }
            }
        }
        return result
    }

    /** [read] at once, for an image of a [synchronous][RandomAccessSource.isSynchronous] source (an array, a file). */
    fun readNow(
        bands: IntArray = IntArray(samplesPerPixel) { it },
        x: Int = 0,
        y: Int = 0,
        width: Int = this.width - x,
        height: Int = this.height - y,
    ): Array<DoubleArray> = runNow { read(bands, x, y, width, height) }

    /** How the samples are stored, checked to be what the reader decodes. */
    private class Layout(
        /** The bits of a sample: less than 8 packed in bytes. */
        val bits: Int,
        val sampleBytes: Int,
        val format: Int,
        val compression: Int,
        val predictor: Int,
        val planar: Boolean,
        val perBlock: Int,
        val blockWidth: Int,
        val blockHeight: Int,
        val across: Int,
        val down: Int,
        val offsets: LongArray,
        val counts: LongArray,
    ) {
        /** The bytes of a row of a block (of packed samples: up to the byte of its last). */
        val rowBytes: Int = (blockWidth * perBlock * bits + 7) / 8
    }

    private fun layout(): Layout {
        val bits = bitsPerSample
        val packed = bits == 1 || bits == 2 || bits == 4
        if (!packed && (bits <= 0 || bits % 8 != 0 || bits > 64)) throw UnsupportedTiffException("Samples of $bits bits")
        val format = sampleFormat
        if (format !in 1..4) throw UnsupportedTiffException("Samples of format $format (complex numbers)")
        if (format == 3 && bits != 16 && bits != 32 && bits != 64) throw UnsupportedTiffException("Floats of $bits bits")
        if (packed && format != 1 && format != 4) throw UnsupportedTiffException("Signed samples of $bits bits")
        val compression = compression
        if (!TiffCompression.isSupported(compression)) {
            throw UnsupportedTiffException("TIFF compression ${TiffCompression.name(compression)} (not none, DEFLATE, LZW, PackBits or zstd)")
        }
        val predictor = predictor
        if (predictor !in 1..3) throw UnsupportedTiffException("TIFF predictor $predictor")
        if (packed && predictor != 1) throw UnsupportedTiffException("TIFF predictor $predictor of samples of $bits bits")
        // The first sample in the least significant bit (never written by GDAL)
        if (packed && int(TiffTags.FILL_ORDER) == 2) throw UnsupportedTiffException("Samples of $bits bits filled from the least significant bit")
        val planar = planarConfiguration == 2
        val bw = blockWidth
        val bh = blockHeight
        require(bw > 0 && bh > 0) { "TIFF blocks of $bw x $bh pixels" }
        val offsets = longs(if (isTiled) TiffTags.TILE_OFFSETS else TiffTags.STRIP_OFFSETS)
            ?: throw IllegalArgumentException("A TIFF image without its data")
        val counts = longs(if (isTiled) TiffTags.TILE_BYTE_COUNTS else TiffTags.STRIP_BYTE_COUNTS)
            ?: throw IllegalArgumentException("A TIFF image without the sizes of its data")
        return Layout(
            bits = bits,
            sampleBytes = bits / 8,
            format = format,
            compression = compression,
            predictor = predictor,
            planar = planar,
            perBlock = if (planar) 1 else samplesPerPixel,
            blockWidth = bw,
            blockHeight = bh,
            across = (width + bw - 1) / bw,
            down = (height + bh - 1) / bh,
            offsets = offsets,
            counts = counts,
        )
    }

    private fun saturated(value: Long): Int = value.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
}

/**
 * A tag of a directory: its type, the number of its values and their bytes.
 *
 * @author Luc Girardin
 */
internal class TiffEntry(val type: Int, val count: Int, val bytes: ByteArray)

/**
 * The numbers of a file in its byte order.
 *
 * @author Luc Girardin
 */
internal class ByteOrder(private val littleEndian: Boolean) {
    private fun u8(bytes: ByteArray, at: Int): Int {
        require(at in bytes.indices) { "The TIFF ends at ${bytes.size}, not after byte $at" }
        return bytes[at].toInt() and 0xFF
    }

    fun u16(bytes: ByteArray, at: Int): Int =
        if (littleEndian) u8(bytes, at) or (u8(bytes, at + 1) shl 8) else (u8(bytes, at) shl 8) or u8(bytes, at + 1)

    fun u32(bytes: ByteArray, at: Int): Long =
        if (littleEndian) u16(bytes, at).toLong() or (u16(bytes, at + 2).toLong() shl 16) else (u16(bytes, at).toLong() shl 16) or u16(bytes, at + 2).toLong()

    fun u64(bytes: ByteArray, at: Int): Long =
        if (littleEndian) u32(bytes, at) or (u32(bytes, at + 4) shl 32) else (u32(bytes, at) shl 32) or u32(bytes, at + 4)

    /** The [i]th value of [entry] as an integer: exact for the integer types, the others truncated. */
    fun integer(entry: TiffEntry, i: Int): Long {
        val p = i * typeSize(entry.type)!!
        val b = entry.bytes
        return when (entry.type) {
            1, 2, 7 -> u8(b, p).toLong()
            6 -> b[p].toLong()
            3 -> u16(b, p).toLong()
            8 -> u16(b, p).toShort().toLong()
            4, 13 -> u32(b, p)
            9 -> u32(b, p).toInt().toLong()
            16, 17, 18 -> u64(b, p)
            else -> number(entry, i).toLong()
        }
    }

    /** The [i]th value of [entry] as a number. */
    fun number(entry: TiffEntry, i: Int): Double {
        val p = i * typeSize(entry.type)!!
        val b = entry.bytes
        return when (entry.type) {
            5 -> u32(b, p).toDouble() / u32(b, p + 4).toDouble()
            10 -> u32(b, p).toInt().toDouble() / u32(b, p + 4).toInt().toDouble()
            11 -> Float.fromBits(u32(b, p).toInt()).toDouble()
            12 -> Double.fromBits(u64(b, p))
            else -> integer(entry, i).toDouble()
        }
    }
}

/** The bytes of a value of a TIFF type, null for a type the reader does not know. */
internal fun typeSize(type: Int): Int? = when (type) {
    1, 2, 6, 7 -> 1
    3, 8 -> 2
    4, 9, 11, 13 -> 4
    5, 10, 12, 16, 17, 18 -> 8
    else -> null
}

/**
 * A TIFF being read: its source, its byte order, its version and the bytes read from its beginning.
 *
 * @author Luc Girardin
 */
internal class TiffFile(val source: RandomAccessSource, val littleEndian: Boolean, val big: Boolean, private val head: ByteArray) {
    val order = ByteOrder(littleEndian)

    /** The [length] bytes at [offset], from the beginning read once when they lie in it. */
    suspend fun bytesAt(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset + length > source.size) {
            throw IllegalArgumentException("The TIFF ends at ${source.size}, not after byte ${offset + length - 1}")
        }
        if (offset + length <= head.size) return head.copyOfRange(offset.toInt(), offset.toInt() + length)
        val bytes = source.read(offset, length)
        require(bytes.size == length) { "The TIFF ends at ${offset + bytes.size}, not after byte ${offset + length - 1}" }
        return bytes
    }

    /** The directory at [offset], the values of its tags read, and the offset of the next one (0 for none). */
    suspend fun directory(offset: Long): Pair<TiffImage, Long> {
        val countSize = if (big) 8 else 2
        val count = (if (big) order.u64(bytesAt(offset, 8), 0) else order.u16(bytesAt(offset, 2), 0).toLong())
        require(count in 0..65_535) { "A TIFF directory of $count entries" }
        val entrySize = if (big) 20 else 12
        val table = bytesAt(offset + countSize, count.toInt() * entrySize + (if (big) 8 else 4))
        val inline = if (big) 8 else 4
        val entries = HashMap<Int, TiffEntry>()
        // the values that do not fit in their entry: their tag, type, count, offset and size
        val elsewhere = ArrayList<LongArray>()
        for (k in 0 until count.toInt()) {
            val e = k * entrySize
            val tag = order.u16(table, e)
            val type = order.u16(table, e + 2)
            val n = if (big) order.u64(table, e + 4) else order.u32(table, e + 4)
            val size = typeSize(type) ?: continue
            require(n in 0..Int.MAX_VALUE / 8) { "A TIFF tag $tag of $n values" }
            val bytes = n * size
            val valueAt = e + if (big) 12 else 8
            if (bytes <= inline) {
                entries[tag] = TiffEntry(type, n.toInt(), table.copyOfRange(valueAt, valueAt + bytes.toInt()))
            } else {
                val at = if (big) order.u64(table, valueAt) else order.u32(table, valueAt)
                if (at < 0 || at + bytes > source.size) throw IllegalArgumentException("The TIFF ends at ${source.size}, not after byte ${at + bytes - 1}")
                elsewhere += longArrayOf(tag.toLong(), type.toLong(), n, at, bytes)
            }
        }
        // those beyond the beginning read together, nearby ones in one read
        val far = elsewhere.filter { it[3] + it[4] > head.size }
        val farBytes = source.readRanges(far.map { it[3] to it[4].toInt() })
        for ((i, v) in far.withIndex()) {
            require(farBytes[i].size.toLong() == v[4]) { "The TIFF ends before the values of its tag ${v[0]}" }
            entries[v[0].toInt()] = TiffEntry(v[1].toInt(), v[2].toInt(), farBytes[i])
        }
        for (v in elsewhere) if (v[3] + v[4] <= head.size) {
            entries[v[0].toInt()] = TiffEntry(v[1].toInt(), v[2].toInt(), head.copyOfRange(v[3].toInt(), (v[3] + v[4]).toInt()))
        }
        val nextAt = count.toInt() * entrySize
        val next = if (big) order.u64(table, nextAt) else order.u32(table, nextAt)
        return TiffImage(this, entries) to next
    }
}
