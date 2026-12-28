/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

/**
 * The text of a block of rows of the CSV writer, in UTF-8: numbers and the texts of dictionaries written into one array,
 * kept from block to block ([clear]). A StringBuilder, its String and the bytes of it were three arrays for each block,
 * and filling new memory is what costs most with many threads at once. For one thread.
 *
 * @author Luc Girardin
 */
internal class Utf8Text(capacity: Int = 256) {
    var bytes = ByteArray(capacity)
        private set
    var size = 0
        private set

    /** The texts whose bytes are not them ([append] with the original), after one another, and where these are. */
    private val originals = ArrayList<String>()
    private val places = ArrayList<IntRange>()

    fun clear() {
        size = 0
        originals.clear()
        places.clear()
    }

    private fun room(n: Int) {
        if (bytes.size - size < n) bytes = bytes.copyOf(maxOf(size + n, bytes.size * 2))
    }

    /** Appends an ASCII character. */
    fun append(ascii: Char) {
        room(1)
        bytes[size++] = ascii.code.toByte()
    }

    fun append(text: String) = append(text.encodeToByteArray())

    fun append(utf8: ByteArray) {
        room(utf8.size)
        // short mostly: a loop rather than the call of a copy
        val into = bytes
        val at = size
        for (i in utf8.indices) into[at + i] = utf8[i]
        size = at + utf8.size
    }

    /** Appends the bytes of the [original] text, which [toString] gives as it was. */
    fun append(utf8: ByteArray, original: String) {
        places.add(size until size + utf8.size)
        originals.add(original)
        append(utf8)
    }

    fun appendLong(value: Long) {
        if (value == Long.MIN_VALUE) {
            append("-9223372036854775808")
            return
        }
        var v = value
        if (v < 0) {
            append('-')
            v = -v
        }
        var n = 1
        var power = 10L
        while (n < 19 && v >= power) {
            n++
            if (n < 19) power *= 10
        }
        digits(v, n, n)
    }

    /** The [n] digits of [v] ≥ 0, a point after the first [whole] of them if there are more. */
    fun digits(v: Long, n: Int, whole: Int) {
        val point = whole < n
        val length = if (point) n + 1 else n
        room(length)
        val into = bytes
        var at = size + length
        size = at
        var rest = v
        var left = n
        while (left > 0) {
            if (point && left == whole) into[--at] = '.'.code.toByte()
            val tenth = rest / 10
            into[--at] = ('0'.code + (rest - tenth * 10).toInt()).toByte()
            rest = tenth
            left--
        }
    }

    override fun toString(): String {
        if (originals.isEmpty()) return bytes.decodeToString(0, size)
        val text = StringBuilder()
        var from = 0
        for ((k, place) in places.withIndex()) {
            text.append(bytes.decodeToString(from, place.first)).append(originals[k])
            from = place.last + 1
        }
        return text.append(bytes.decodeToString(from, size)).toString()
    }
}
