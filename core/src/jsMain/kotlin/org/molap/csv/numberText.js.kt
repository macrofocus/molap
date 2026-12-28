/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

internal actual class CsvText actual constructor(capacity: Int) {
    private val text = StringBuilder(capacity)
    /** The last character of the text last given: read only for V8 to join it (see [toString]), and kept so that it is. */
    private var last = ' '

    actual fun clear() { text.clear() }
    actual fun append(ascii: Char) { text.append(ascii) }
    actual fun append(field: CsvField) { text.append(field.text) }
    actual fun appendInt(value: Int) { text.append(value) }
    actual fun appendLong(value: Long) { text.append(value) }
    actual fun appendDouble(value: Double) { text.append(value) }
    actual fun appendBoolean(value: Boolean) { text.append(value) }
    actual fun utf8(out: (ByteArray, Int) -> Unit) = toString().encodeToByteArray().let { out(it, it.size) }
    // V8 keeps a string appended to as a tree of its pieces, joined when a character is asked for: here, while those of
    // the block are in the cache, rather than millions of them when the whole text is written
    actual override fun toString(): String {
        val s = text.toString()
        if (s.isNotEmpty()) last = s[s.length - 1]
        return s
    }
}

internal actual class CsvField actual constructor(val text: String)

internal actual fun multiplyHigh(x: Long, y: Long): Long = multiplyHighOfUnsigned(x, y)
