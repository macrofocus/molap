/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteBuilder

/**
 * The Thrift compact protocol, in which Parquet writes its footer and page headers: structs of numbered fields, with
 * zigzag varints, and the field numbers as deltas from the previous field of the struct.
 *
 * @author Luc Girardin
 */
internal object CompactType {
    const val STOP = 0
    const val TRUE = 1
    const val FALSE = 2
    const val BYTE = 3
    const val I16 = 4
    const val I32 = 5
    const val I64 = 6
    const val DOUBLE = 7
    const val BINARY = 8
    const val LIST = 9
    const val SET = 10
    const val MAP = 11
    const val STRUCT = 12
}

/**
 * Reads the compact protocol from [bytes], starting at [position].
 *
 * @author Luc Girardin
 */
internal class CompactReader(private val bytes: ByteArray, var position: Int = 0, private val end: Int = bytes.size) {
    private val lastFields = IntArray(64)
    private var depth = 0
    private var lastField = 0

    /** The type of the boolean field just read, whose value is in its type. */
    private var booleanValue = false

    fun structBegin() {
        require(depth < lastFields.size) { "Thrift structs nested too deeply" }
        lastFields[depth++] = lastField
        lastField = 0
    }

    fun structEnd() {
        lastField = lastFields[--depth]
    }

    /** The next field of the struct as its type shl 16 or its id, or [CompactType.STOP] at its end. */
    fun field(): Int {
        val header = byte()
        val type = header and 0x0f
        if (type == CompactType.STOP) return CompactType.STOP
        val delta = header ushr 4
        val id = if (delta == 0) zigzag32(varint().toInt()) else lastField + delta
        lastField = id
        if (type == CompactType.TRUE || type == CompactType.FALSE) booleanValue = type == CompactType.TRUE
        return (type shl 16) or (id and 0xffff)
    }

    fun byte(): Int {
        require(position < end) { "Truncated Thrift data" }
        return bytes[position++].toInt() and 0xff
    }

    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val b = byte()
            result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            require(shift < 70) { "Damaged Thrift varint" }
        }
    }

    private fun zigzag32(n: Int): Int = (n ushr 1) xor -(n and 1)

    fun i32(): Int = zigzag32(varint().toInt())

    fun i64(): Long {
        val n = varint()
        return (n ushr 1) xor -(n and 1)
    }

    /** The value of a boolean field (in its type), or of a boolean element of a list (a byte). */
    fun bool(inField: Boolean = true): Boolean = if (inField) booleanValue else byte() == CompactType.TRUE

    fun double(): Double {
        require(position + 8 <= end) { "Truncated Thrift data" }
        var bits = 0L
        for (i in 7 downTo 0) bits = (bits shl 8) or (bytes[position + i].toLong() and 0xff)
        position += 8
        return Double.fromBits(bits)
    }

    fun binary(): ByteArray {
        val length = varint().toInt()
        require(length >= 0 && position + length <= end) { "Truncated Thrift data" }
        return bytes.copyOfRange(position, position + length).also { position += length }
    }

    fun string(): String {
        val length = varint().toInt()
        require(length >= 0 && position + length <= end) { "Truncated Thrift data" }
        return bytes.decodeToString(position, position + length).also { position += length }
    }

    /** The header of a list: its element type shl 32 or its size. */
    fun listBegin(): Long {
        val header = byte()
        val size = if (header ushr 4 == 15) varint().toInt() else header ushr 4
        require(size >= 0) { "Damaged Thrift list" }
        return ((header and 0x0f).toLong() shl 32) or size.toLong()
    }

    inline fun <T> list(read: (elementType: Int) -> T): List<T> {
        val header = listBegin()
        val type = (header ushr 32).toInt()
        val size = header.toInt()
        return List(size) { read(type) }
    }

    /** Skips a value of [type]. */
    fun skip(type: Int) {
        when (type) {
            CompactType.TRUE, CompactType.FALSE -> {}
            CompactType.BYTE -> byte()
            CompactType.I16, CompactType.I32, CompactType.I64 -> varint()
            CompactType.DOUBLE -> position += 8
            CompactType.BINARY -> {
                val length = varint().toInt()
                require(length >= 0 && position + length <= end) { "Truncated Thrift data" }
                position += length
            }
            CompactType.LIST, CompactType.SET -> {
                val header = listBegin()
                val elementType = (header ushr 32).toInt()
                repeat(header.toInt()) { if (elementType == CompactType.TRUE || elementType == CompactType.FALSE) byte() else skip(elementType) }
            }
            CompactType.MAP -> {
                val size = varint().toInt()
                if (size > 0) {
                    val types = byte()
                    repeat(size) {
                        skip(types ushr 4)
                        skip(types and 0x0f)
                    }
                }
            }
            CompactType.STRUCT -> {
                structBegin()
                while (true) {
                    val field = field()
                    if (field == CompactType.STOP) break
                    skip(field ushr 16)
                }
                structEnd()
            }
            else -> throw IllegalArgumentException("Damaged Thrift data: type $type")
        }
    }

    /** Reads a struct, calling [field] with the id and type of each field (which must read or [skip] its value). */
    inline fun struct(field: (id: Int, type: Int) -> Unit) {
        structBegin()
        while (true) {
            val header = field()
            if (header == CompactType.STOP) break
            field(header and 0xffff, header ushr 16)
        }
        structEnd()
    }
}

/**
 * Writes the compact protocol.
 *
 * @author Luc Girardin
 */
internal class CompactWriter(val out: ByteBuilder = ByteBuilder()) {
    private val lastFields = IntArray(64)
    private var depth = 0
    private var lastField = 0

    fun structBegin() {
        lastFields[depth++] = lastField
        lastField = 0
    }

    fun structEnd() {
        out.byte(CompactType.STOP)
        lastField = lastFields[--depth]
    }

    private fun fieldHeader(id: Int, type: Int) {
        val delta = id - lastField
        if (delta in 1..15) {
            out.byte((delta shl 4) or type)
        } else {
            out.byte(type)
            varint(((id shl 1) xor (id shr 31)).toLong() and 0xffffffffL)
        }
        lastField = id
    }

    fun varint(value: Long) {
        var n = value
        while (n and 0x7fL.inv() != 0L) {
            out.byte(((n and 0x7f) or 0x80).toInt())
            n = n ushr 7
        }
        out.byte(n.toInt())
    }

    fun i32Value(value: Int) = varint(((value shl 1) xor (value shr 31)).toLong() and 0xffffffffL)

    fun i64Value(value: Long) = varint((value shl 1) xor (value shr 63))

    fun binaryValue(value: ByteArray) {
        varint(value.size.toLong())
        out.bytes(value)
    }

    fun stringValue(value: String) = binaryValue(value.encodeToByteArray())

    fun bool(id: Int, value: Boolean) = fieldHeader(id, if (value) CompactType.TRUE else CompactType.FALSE)

    fun byte(id: Int, value: Int) {
        fieldHeader(id, CompactType.BYTE)
        out.byte(value)
    }

    fun i32(id: Int, value: Int) {
        fieldHeader(id, CompactType.I32)
        i32Value(value)
    }

    fun i64(id: Int, value: Long) {
        fieldHeader(id, CompactType.I64)
        i64Value(value)
    }

    fun double(id: Int, value: Double) {
        fieldHeader(id, CompactType.DOUBLE)
        val bits = value.toRawBits()
        for (i in 0 until 8) out.byte((bits ushr (8 * i)).toInt())
    }

    fun binary(id: Int, value: ByteArray) {
        fieldHeader(id, CompactType.BINARY)
        binaryValue(value)
    }

    fun string(id: Int, value: String) = binary(id, value.encodeToByteArray())

    /** A struct field, whose fields [write] writes. */
    inline fun struct(id: Int, write: CompactWriter.() -> Unit) {
        fieldHeaderPublic(id, CompactType.STRUCT)
        structBegin()
        write()
        structEnd()
    }

    fun fieldHeaderPublic(id: Int, type: Int) = fieldHeader(id, type)

    fun listBegin(id: Int, elementType: Int, size: Int) {
        fieldHeader(id, CompactType.LIST)
        if (size < 15) out.byte((size shl 4) or elementType) else {
            out.byte(0xf0 or elementType)
            varint(size.toLong())
        }
    }

    /** A list of structs, each written by [write]. */
    inline fun <T> structList(id: Int, elements: List<T>, write: CompactWriter.(T) -> Unit) {
        listBegin(id, CompactType.STRUCT, elements.size)
        for (element in elements) {
            structBegin()
            write(element)
            structEnd()
        }
    }

    fun i32List(id: Int, elements: List<Int>) {
        listBegin(id, CompactType.I32, elements.size)
        for (element in elements) i32Value(element)
    }

    /** A list of booleans: one byte each, [CompactType.TRUE] or [CompactType.FALSE]. */
    fun boolList(id: Int, elements: List<Boolean>) {
        listBegin(id, CompactType.TRUE, elements.size)
        for (element in elements) out.byte(if (element) CompactType.TRUE else CompactType.FALSE)
    }

    fun binaryList(id: Int, elements: List<ByteArray>) {
        listBegin(id, CompactType.BINARY, elements.size)
        for (element in elements) binaryValue(element)
    }

    fun i64List(id: Int, elements: List<Long>) {
        listBegin(id, CompactType.I64, elements.size)
        for (element in elements) i64Value(element)
    }

    fun stringList(id: Int, elements: List<String>) {
        listBegin(id, CompactType.BINARY, elements.size)
        for (element in elements) stringValue(element)
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}
