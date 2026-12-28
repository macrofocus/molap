/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.io

/**
 * Reading and writing little-endian numbers in arrays, as zip and Parquet store them.
 *
 * @author Luc Girardin
 */
object LittleEndian {
    /** The unsigned 16-bit integer at the position [at]. */
    fun short(bytes: ByteArray, at: Int): Int = (bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8)

    /** The 32-bit integer at the position [at]. */
    fun int(bytes: ByteArray, at: Int): Int = short(bytes, at) or (short(bytes, at + 2) shl 16)

    /** The unsigned 32-bit number at [at]. */
    fun uint(bytes: ByteArray, at: Int): Long = int(bytes, at).toLong() and 0xffffffffL

    /** The 64-bit integer at the position [at]. */
    fun long(bytes: ByteArray, at: Int): Long = uint(bytes, at) or (uint(bytes, at + 4) shl 32)

    /** Writes the lower 16 bits of the [value] at the position [at]. */
    fun putShort(bytes: ByteArray, at: Int, value: Int) {
        bytes[at] = value.toByte()
        bytes[at + 1] = (value ushr 8).toByte()
    }

    /** Writes the 32-bit integer [value] at the position [at]. */
    fun putInt(bytes: ByteArray, at: Int, value: Int) {
        putShort(bytes, at, value)
        putShort(bytes, at + 2, value ushr 16)
    }

    /** Writes the 64-bit integer [value] at the position [at]. */
    fun putLong(bytes: ByteArray, at: Int, value: Long) {
        putInt(bytes, at, value.toInt())
        putInt(bytes, at + 4, (value ushr 32).toInt())
    }
}

/**
 * A growable array to which little-endian numbers are appended.
 *
 * @author Luc Girardin
 */
class ByteBuilder(initialCapacity: Int = 256) {
    private var buffer = ByteArray(maxOf(16, initialCapacity))

    /** The number of bytes written. */
    var size: Int = 0
        private set

    private fun ensure(extra: Int) {
        if (size + extra > buffer.size) buffer = buffer.copyOf(maxOf(size + extra, buffer.size * 2))
    }

    /** Adds the lower 8 bits of the [value]. */
    fun byte(value: Int): ByteBuilder {
        ensure(1)
        buffer[size++] = value.toByte()
        return this
    }

    /** Adds the lower 16 bits of the [value]. */
    fun short(value: Int): ByteBuilder {
        ensure(2)
        LittleEndian.putShort(buffer, size, value)
        size += 2
        return this
    }

    /** Adds the 32-bit integer [value]. */
    fun int(value: Int): ByteBuilder {
        ensure(4)
        LittleEndian.putInt(buffer, size, value)
        size += 4
        return this
    }

    /** Adds the 64-bit integer [value]. */
    fun long(value: Long): ByteBuilder {
        ensure(8)
        LittleEndian.putLong(buffer, size, value)
        size += 8
        return this
    }

    /** Adds the bytes of [value] from [offset], [length] of them. */
    fun bytes(value: ByteArray, offset: Int = 0, length: Int = value.size - offset): ByteBuilder {
        ensure(length)
        value.copyInto(buffer, size, offset, offset + length)
        size += length
        return this
    }

    /** The array backing the builder, room made for [extra] more bytes after [size], to write them there and [advance]. */
    internal fun reserve(extra: Int): ByteArray {
        ensure(extra)
        return buffer
    }

    /** [count] bytes written after [size] (in the array of [reserve]) taken in. */
    internal fun advance(count: Int) {
        size += count
    }

    /** The array backing the builder, valid up to [size]. */
    fun buffer(): ByteArray = buffer

    /** Removes every byte. */
    fun clear() {
        size = 0
    }

    /** A copy of the bytes written. */
    fun toByteArray(): ByteArray = buffer.copyOf(size)
}
