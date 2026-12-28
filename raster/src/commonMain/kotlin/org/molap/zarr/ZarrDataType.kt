/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zarr

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The type of the elements of a Zarr array: a number, a boolean, a date or duration of numpy (datetime64,
 * timedelta64: an int64 count of [unit]s from 1970), or a string (fixed: bytes or UTF-32 of [size] bytes; variable:
 * the vlen-utf8 codec).
 *
 * @author Luc Girardin
 */
class ZarrDataType(
    val kind: Kind,
    /** The bytes of an element (0 for the strings of variable length). */
    val size: Int,
    /** The unit of a datetime64 or timedelta64 (ns, us, ms, s, m, h, D, W). */
    val unit: String? = null,
    /** Its multiple of the unit (datetime64[10s]: 10). */
    val unitCount: Long = 1,
) {
    /** What the elements are; the strings are of bytes or UTF-32 of a fixed length, or of a variable length. */
    enum class Kind { BOOL, INT, UINT, FLOAT, DATETIME, TIMEDELTA, BYTES, UNICODE, STRING }

    /** Whether the elements are numbers or booleans. */
    val isNumeric: Boolean get() = kind == Kind.BOOL || kind == Kind.INT || kind == Kind.UINT || kind == Kind.FLOAT
    /** Whether the elements are strings. */
    val isString: Boolean get() = kind == Kind.BYTES || kind == Kind.UNICODE || kind == Kind.STRING

    override fun toString(): String = when (kind) {
        Kind.BOOL -> "bool"
        Kind.INT -> "int${size * 8}"
        Kind.UINT -> "uint${size * 8}"
        Kind.FLOAT -> "float${size * 8}"
        Kind.DATETIME -> "datetime64[${if (unitCount != 1L) "$unitCount" else ""}$unit]"
        Kind.TIMEDELTA -> "timedelta64[${if (unitCount != 1L) "$unitCount" else ""}$unit]"
        Kind.BYTES -> "bytes$size"
        Kind.UNICODE -> "unicode${size / 4}"
        Kind.STRING -> "string"
    }

    companion object {
        /** A numpy type string of Zarr 2 ("<f4", ">i8", "|u1", "|b1", "<M8[ns]", "|S10", "<U5", "|O") and its byte order. */
        fun parseV2(dtype: String): Pair<ZarrDataType, Boolean> {
            require(dtype.length >= 2) { "Unsupported dtype $dtype" }
            val bigEndian = dtype[0] == '>'
            val code = dtype[1]
            val rest = dtype.substring(2)
            val type = when (code) {
                'b' -> ZarrDataType(Kind.BOOL, 1)
                'i' -> ZarrDataType(Kind.INT, rest.toInt())
                'u' -> ZarrDataType(Kind.UINT, rest.toInt())
                'f' -> ZarrDataType(Kind.FLOAT, rest.toInt())
                'M', 'm' -> {
                    val (count, unit) = unitOf(rest.substringAfter('[', "").substringBefore(']'))
                    ZarrDataType(if (code == 'M') Kind.DATETIME else Kind.TIMEDELTA, 8, unit, count)
                }
                'S' -> ZarrDataType(Kind.BYTES, rest.toInt())
                'U' -> ZarrDataType(Kind.UNICODE, rest.toInt() * 4)
                'O' -> ZarrDataType(Kind.STRING, 0)
                else -> throw IllegalArgumentException("Unsupported dtype $dtype")
            }
            return type to bigEndian
        }

        /** A data_type of Zarr 3: a name ("float32", "string"...) or an extension object (numpy.datetime64...). */
        fun parseV3(element: JsonElement): ZarrDataType {
            if (element is JsonObject) {
                val name = element["name"]?.jsonPrimitive?.contentOrNull ?: ""
                val configuration = element["configuration"]?.jsonObject
                return when (name) {
                    "numpy.datetime64", "numpy.timedelta64" -> {
                        val unit = configuration?.get("unit")?.jsonPrimitive?.contentOrNull ?: "ns"
                        val scale = configuration?.get("scale_factor")?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 1L
                        ZarrDataType(if (name == "numpy.datetime64") Kind.DATETIME else Kind.TIMEDELTA, 8, unit, scale)
                    }
                    "fixed_length_utf32", "numpy.fixed_length_utf32" ->
                        ZarrDataType(Kind.UNICODE, configuration?.get("length_bytes")?.jsonPrimitive?.contentOrNull?.toInt() ?: 4)
                    "fixed_length_bytes", "numpy.fixed_length_bytes", "null_terminated_bytes", "numpy.static_byte_string" ->
                        ZarrDataType(Kind.BYTES, configuration?.get("length_bytes")?.jsonPrimitive?.contentOrNull?.toInt() ?: 1)
                    else -> throw IllegalArgumentException("Unsupported data type $element")
                }
            }
            return when (val name = (element as JsonPrimitive).content) {
                "bool" -> ZarrDataType(Kind.BOOL, 1)
                "int8", "int16", "int32", "int64" -> ZarrDataType(Kind.INT, name.removePrefix("int").toInt() / 8)
                "uint8", "uint16", "uint32", "uint64" -> ZarrDataType(Kind.UINT, name.removePrefix("uint").toInt() / 8)
                "float16", "float32", "float64" -> ZarrDataType(Kind.FLOAT, name.removePrefix("float").toInt() / 8)
                "string", "variable_length_utf8" -> ZarrDataType(Kind.STRING, 0)
                else -> throw IllegalArgumentException("Unsupported data type $name")
            }
        }

        private fun unitOf(spec: String): Pair<Long, String> {
            if (spec.isEmpty()) return 1L to "ns"
            val digits = spec.takeWhile { it.isDigit() }
            return (digits.toLongOrNull() ?: 1L) to spec.substring(digits.length)
        }
    }
}

/**
 * The elements of a decoded chunk, in the order of their encoding (C order of the encoded shape), read as numbers,
 * long integers (dates, int64 exactly) or strings.
 *
 * @author Luc Girardin
 */
internal sealed class ChunkValues {
    abstract val size: Int
    abstract fun double(i: Int): Double
    abstract fun long(i: Int): Long
    abstract fun string(i: Int): String?

    /** The elements of [type] in [bytes], little-endian unless [bigEndian]. */
    class Raw(val bytes: ByteArray, val type: ZarrDataType, val bigEndian: Boolean) : ChunkValues() {
        private val width = type.size
        override val size: Int = if (width == 0) 0 else bytes.size / width

        private fun bits(i: Int): Long {
            val at = i * width
            var value = 0L
            if (bigEndian) {
                for (k in 0 until width) value = (value shl 8) or (bytes[at + k].toLong() and 0xff)
            } else {
                for (k in width - 1 downTo 0) value = (value shl 8) or (bytes[at + k].toLong() and 0xff)
            }
            return value
        }

        override fun double(i: Int): Double = when (type.kind) {
            ZarrDataType.Kind.FLOAT -> when (width) {
                4 -> Float.fromBits(bits(i).toInt()).toDouble()
                8 -> Double.fromBits(bits(i))
                2 -> halfToFloat(bits(i).toInt()).toDouble()
                else -> Double.NaN
            }
            ZarrDataType.Kind.INT -> signed(bits(i)).toDouble()
            ZarrDataType.Kind.UINT -> if (width == 8) bits(i).toULong().toDouble() else bits(i).toDouble()
            ZarrDataType.Kind.BOOL -> if (bits(i) != 0L) 1.0 else 0.0
            ZarrDataType.Kind.DATETIME, ZarrDataType.Kind.TIMEDELTA -> bits(i).let { if (it == Long.MIN_VALUE) Double.NaN else it.toDouble() }
            else -> string(i)?.toDoubleOrNull() ?: Double.NaN
        }

        override fun long(i: Int): Long = when (type.kind) {
            ZarrDataType.Kind.FLOAT -> double(i).toLong()
            ZarrDataType.Kind.INT -> signed(bits(i))
            else -> bits(i)
        }

        private fun signed(value: Long): Long = if (width == 8) value else (value shl (64 - width * 8)) shr (64 - width * 8)

        override fun string(i: Int): String? = when (type.kind) {
            ZarrDataType.Kind.BYTES -> {
                var end = i * width + width
                while (end > i * width && bytes[end - 1] == 0.toByte()) end--
                bytes.decodeToString(i * width, end)
            }
            ZarrDataType.Kind.UNICODE -> buildString {
                for (c in 0 until width / 4) {
                    val at = i * width + c * 4
                    val code = if (bigEndian) {
                        ((bytes[at].toInt() and 0xff) shl 24) or ((bytes[at + 1].toInt() and 0xff) shl 16) or
                            ((bytes[at + 2].toInt() and 0xff) shl 8) or (bytes[at + 3].toInt() and 0xff)
                    } else {
                        (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8) or
                            ((bytes[at + 2].toInt() and 0xff) shl 16) or ((bytes[at + 3].toInt() and 0xff) shl 24)
                    }
                    if (code == 0) break
                    appendCodePoint(code)
                }
            }
            ZarrDataType.Kind.BOOL -> (bits(i) != 0L).toString()
            ZarrDataType.Kind.FLOAT -> double(i).toString()
            else -> long(i).toString()
        }
    }

    /** Numbers already decoded (by a filter such as FixedScaleOffset). */
    class Doubles(val values: DoubleArray) : ChunkValues() {
        override val size: Int get() = values.size
        override fun double(i: Int): Double = values[i]
        override fun long(i: Int): Long = values[i].toLong()
        override fun string(i: Int): String? = values[i].toString()
    }

    /** Strings of variable length (vlen-utf8). */
    class Strings(val values: Array<String?>) : ChunkValues() {
        override val size: Int get() = values.size
        override fun double(i: Int): Double = values[i]?.toDoubleOrNull() ?: Double.NaN
        override fun long(i: Int): Long = values[i]?.toLongOrNull() ?: 0L
        override fun string(i: Int): String? = values[i]
    }

    /** Every element the same (a chunk that was not written: the fill value). */
    class Constant(override val size: Int, val number: Double, val integer: Long, val text: String?) : ChunkValues() {
        override fun double(i: Int): Double = number
        override fun long(i: Int): Long = integer
        override fun string(i: Int): String? = text
    }
}

private fun StringBuilder.appendCodePoint(code: Int) {
    if (code < 0x10000) {
        append(code.toChar())
    } else {
        val c = code - 0x10000
        append((0xD800 + (c shr 10)).toChar())
        append((0xDC00 + (c and 0x3FF)).toChar())
    }
}

/** IEEE 754 half precision to single. */
internal fun halfToFloat(half: Int): Float {
    val sign = (half ushr 15) and 1
    val exponent = (half ushr 10) and 0x1f
    val mantissa = half and 0x3ff
    // Subnormal: mantissa x 2^-24
    if (exponent == 0) return (if (sign == 1) -mantissa else mantissa) * 5.9604645E-8f
    val bits = when (exponent) {
        31 -> (sign shl 31) or (0xff shl 23) or (mantissa shl 13)
        else -> (sign shl 31) or ((exponent - 15 + 127) shl 23) or (mantissa shl 13)
    }
    return Float.fromBits(bits)
}
