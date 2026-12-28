/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zarr

import org.molap.array.cStrides
import org.molap.compression.Blosc
import org.molap.compression.Inflate
import org.molap.compression.Lz4
import org.molap.compression.Zstd
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A chunk decoded: its elements, and where the element of each position (in the order of the array) is among them.
 *
 * @author Luc Girardin
 */
internal class DecodedChunk(val values: ChunkValues, val strides: IntArray) {
    val bytes: Long get() = when (values) {
        is ChunkValues.Raw -> values.bytes.size.toLong()
        is ChunkValues.Doubles -> values.values.size * 8L
        is ChunkValues.Strings -> values.values.size * 32L
        is ChunkValues.Constant -> 16L
    }
}

/**
 * Decodes the bytes stored for a chunk of the given shape.
 *
 * @author Luc Girardin
 */
internal interface ChunkDecoder {
    fun decode(bytes: ByteArray, shape: IntArray): DecodedChunk
}

/**
 * A codec turning bytes into bytes (a compressor, a checksum).
 *
 * @author Luc Girardin
 */
internal fun interface BytesCodec {
    fun decode(bytes: ByteArray): ByteArray
}

/** The bytes-to-bytes codec named [name] (of Zarr 3, or the id of a numcodecs compressor of Zarr 2). */
internal fun bytesCodec(name: String, configuration: JsonObject?): BytesCodec = when (name.removePrefix("numcodecs.")) {
    "blosc" -> BytesCodec { Blosc.decompress(it) }
    "zstd" -> BytesCodec { Zstd.decompress(it) }
    "gzip" -> BytesCodec { Inflate.gunzip(it) }
    // zlib: a header of 2 bytes, the DEFLATE stream, an Adler-32 not checked
    "zlib" -> BytesCodec { Inflate.inflateRaw(it, 2, it.size - 2) }
    // numcodecs LZ4: the size decompressed (int32, little-endian), then an LZ4 block
    "lz4" -> BytesCodec {
        val size = (it[0].toInt() and 0xff) or ((it[1].toInt() and 0xff) shl 8) or ((it[2].toInt() and 0xff) shl 16) or ((it[3].toInt() and 0xff) shl 24)
        Lz4.decompressBlock(it, 4, it.size - 4, size)
    }
    // The checksum of the last 4 bytes (not verified)
    "crc32c" -> BytesCodec { it.copyOf(it.size - 4) }
    else -> throw UnsupportedZarrException("The codec $name${configuration?.let { " $it" } ?: ""} is not supported")
}

/**
 * A codec this reader does not know.
 *
 * @author Luc Girardin
 */
class UnsupportedZarrException(message: String) : IllegalArgumentException(message)

/**
 * The codecs of Zarr 3 down to the bytes of a chunk: the array-to-array codecs (transpose), the array-to-bytes one
 * (bytes, vlen-utf8), then the bytes-to-bytes ones (compressors, checksums), decoded in the reverse order.
 *
 * @author Luc Girardin
 */
internal class V3Decoder(
    private val type: ZarrDataType,
    private val transposes: List<IntArray>,
    private val bigEndian: Boolean,
    private val vlen: Boolean,
    private val compressors: List<BytesCodec>,
) : ChunkDecoder {
    override fun decode(bytes: ByteArray, shape: IntArray): DecodedChunk {
        var data = bytes
        for (codec in compressors.asReversed()) data = codec.decode(data)
        val values = if (vlen) ChunkValues.Strings(decodeVlenUtf8(data)) else ChunkValues.Raw(data, type, bigEndian)
        // The encoded shape: each transpose permutes the shape it was given
        var encoded = shape
        val permutations = mutableListOf<IntArray>()
        for (order in transposes) {
            encoded = IntArray(order.size) { encoded[order[it]] }
            permutations += order
        }
        // From the strides of the encoded shape (C order) back to those of the positions of the array
        var strides = cStrides(encoded)
        for (order in permutations.asReversed()) {
            val back = IntArray(order.size)
            for (k in order.indices) back[order[k]] = strides[k]
            strides = back
        }
        return DecodedChunk(values, strides)
    }

    companion object {
        /** The decoder of [codecs] (the "codecs" of zarr.json, without the sharding one). */
        fun of(type: ZarrDataType, codecs: List<JsonObject>): V3Decoder {
            val transposes = mutableListOf<IntArray>()
            var bigEndian = false
            var vlen = false
            val compressors = mutableListOf<BytesCodec>()
            var serializer = false
            for (codec in codecs) {
                val name = codec["name"]!!.jsonPrimitive.content
                val configuration = codec["configuration"] as? JsonObject
                when (name) {
                    "transpose" -> {
                        require(!serializer) { "transpose after the bytes codec" }
                        transposes += configuration!!["order"]!!.jsonArray.map { it.jsonPrimitive.intOrNull!! }.toIntArray()
                    }
                    "bytes", "endian" -> {
                        serializer = true
                        bigEndian = configuration?.get("endian")?.jsonPrimitive?.contentOrNull == "big"
                    }
                    "vlen-utf8", "vlen-bytes" -> {
                        serializer = true
                        vlen = true
                    }
                    "sharding_indexed" -> throw UnsupportedZarrException("Shards within shards are not supported")
                    else -> compressors += bytesCodec(name, configuration)
                }
            }
            return V3Decoder(type, transposes, bigEndian, vlen, compressors)
        }
    }
}

/**
 * The compressor and filters of Zarr 2: the chunk decompressed, then the filters undone in the reverse order (Delta,
 * FixedScaleOffset, Shuffle, AsType, vlen-utf8; Quantize and BitRound need nothing), the elements in C or Fortran
 * [order].
 *
 * @author Luc Girardin
 */
internal class V2Decoder(
    private val type: ZarrDataType,
    private val bigEndian: Boolean,
    private val fortran: Boolean,
    private val compressor: BytesCodec?,
    private val filters: List<JsonObject>,
) : ChunkDecoder {
    override fun decode(bytes: ByteArray, shape: IntArray): DecodedChunk {
        var data: Any = compressor?.decode(bytes) ?: bytes
        for (filter in filters.asReversed()) data = undo(filter, data)
        val values = when (data) {
            is ChunkValues -> data
            else -> ChunkValues.Raw(data as ByteArray, type, bigEndian)
        }
        val strides = if (fortran) {
            val s = IntArray(shape.size)
            var stride = 1
            for (k in shape.indices) {
                s[k] = stride
                stride *= shape[k]
            }
            s
        } else {
            cStrides(shape)
        }
        return DecodedChunk(values, strides)
    }

    private fun undo(filter: JsonObject, data: Any): Any {
        val id = filter["id"]!!.jsonPrimitive.content
        fun dtype(key: String): Pair<ZarrDataType, Boolean> = filter[key]?.jsonPrimitive?.contentOrNull?.let { ZarrDataType.parseV2(it) } ?: (type to bigEndian)
        return when (id) {
            "delta" -> {
                val (t, big) = dtype("dtype")
                val raw = data as ByteArray
                val values = ChunkValues.Raw(raw, t, big)
                val out = ByteArray(raw.size)
                var sum = 0L
                var sumDouble = 0.0
                for (i in 0 until values.size) {
                    if (t.kind == ZarrDataType.Kind.FLOAT) {
                        sumDouble += values.double(i)
                        writeFloat(out, i, t.size, sumDouble, big)
                    } else {
                        sum += values.long(i)
                        writeInt(out, i, t.size, sum, big)
                    }
                }
                out
            }
            "fixedscaleoffset" -> {
                val (astype, big) = dtype("astype")
                val scale = filter["scale"]!!.jsonPrimitive.doubleOrNull!!
                val offset = filter["offset"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                val values = ChunkValues.Raw(data as ByteArray, astype, big)
                ChunkValues.Doubles(DoubleArray(values.size) { values.double(it) / scale + offset })
            }
            "astype" -> {
                val (encoded, big) = dtype("encode_dtype")
                val values = ChunkValues.Raw(data as ByteArray, encoded, big)
                ChunkValues.Doubles(DoubleArray(values.size) { values.double(it) })
            }
            "shuffle" -> {
                val raw = data as ByteArray
                val size = filter["elementsize"]?.jsonPrimitive?.intOrNull ?: type.size
                val out = ByteArray(raw.size)
                Blosc.unshuffle(size, raw.size, raw, out, 0)
                out
            }
            "quantize", "bitround" -> data
            "vlen-utf8", "vlen-bytes" -> ChunkValues.Strings(decodeVlenUtf8(data as ByteArray))
            else -> throw UnsupportedZarrException("The filter $id is not supported")
        }
    }

    companion object {
        fun of(type: ZarrDataType, bigEndian: Boolean, order: String?, compressor: JsonElement?, filters: JsonElement?): V2Decoder {
            val codec = (compressor as? JsonObject)?.let { bytesCodec(it["id"]!!.jsonPrimitive.content, it) }
            val list = (filters as? JsonArray)?.map { it.jsonObject } ?: emptyList()
            return V2Decoder(type, bigEndian, order == "F", codec, list)
        }
    }
}

/** The strings of vlen-utf8: their number (int32), then each as its length (int32) and its UTF-8 bytes. */
internal fun decodeVlenUtf8(bytes: ByteArray): Array<String?> {
    fun int(at: Int): Int = (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8) or
        ((bytes[at + 2].toInt() and 0xff) shl 16) or ((bytes[at + 3].toInt() and 0xff) shl 24)
    val count = int(0)
    var at = 4
    return Array(count) {
        val length = int(at)
        at += 4
        bytes.decodeToString(at, at + length).also { at += length }
    }
}

private fun writeInt(out: ByteArray, i: Int, width: Int, value: Long, bigEndian: Boolean) {
    for (k in 0 until width) {
        val byte = (value ushr (8 * k)).toByte()
        out[i * width + if (bigEndian) width - 1 - k else k] = byte
    }
}

private fun writeFloat(out: ByteArray, i: Int, width: Int, value: Double, bigEndian: Boolean) {
    val bits = if (width == 4) value.toFloat().toRawBits().toLong() else value.toRawBits()
    writeInt(out, i, width, bits, bigEndian)
}

/** The value of a fill_value of the metadata (a number, "NaN", "Infinity", the hex bits of Zarr 3, a boolean, null). */
internal fun fillNumber(element: JsonElement?, type: ZarrDataType): Double {
    if (element == null || element is JsonNull) return Double.NaN
    val primitive = element.jsonPrimitive
    if (!primitive.isString) {
        primitive.content.toBooleanStrictOrNull()?.let { return if (it) 1.0 else 0.0 }
        return primitive.doubleOrNull ?: Double.NaN
    }
    return when (val text = primitive.content) {
        "NaN", "NaT" -> Double.NaN
        "Infinity" -> Double.POSITIVE_INFINITY
        "-Infinity" -> Double.NEGATIVE_INFINITY
        else -> if (text.startsWith("0x") && type.kind == ZarrDataType.Kind.FLOAT) {
            val bits = text.substring(2).toULong(16).toLong()
            if (type.size == 4) Float.fromBits(bits.toInt()).toDouble() else if (type.size == 2) halfToFloat(bits.toInt()).toDouble() else Double.fromBits(bits)
        } else {
            text.toDoubleOrNull() ?: Double.NaN
        }
    }
}
