/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

internal actual class CsvText actual constructor(capacity: Int) {
    private val text = Utf8Text(capacity)

    actual fun clear() = text.clear()
    actual fun append(ascii: Char) = text.append(ascii)
    actual fun append(field: CsvField) = if (field.original == null) text.append(field.bytes) else text.append(field.bytes, field.original)
    actual fun appendInt(value: Int) = text.appendLong(value.toLong())
    actual fun appendLong(value: Long) = text.appendLong(value)
    actual fun appendDouble(value: Double) = DoubleText.append(value, text)
    actual fun appendBoolean(value: Boolean) = text.append(if (value) TRUE else FALSE)
    actual fun utf8(out: (ByteArray, Int) -> Unit) = out(text.bytes, text.size)
    // Kotlin/Wasm decodes UTF-8 a character at a time (half the time of the text): not where all are ASCII
    actual override fun toString(): String {
        val bytes = text.bytes
        val chars = CharArray(text.size)
        var all = 0
        for (i in chars.indices) {
            val b = bytes[i].toInt()
            all = all or b
            chars[i] = b.toChar()
        }
        return if (all >= 0) chars.concatToString() else text.toString()
    }
}

internal actual class CsvField actual constructor(text: String) {
    val bytes = text.encodeToByteArray()

    /** The text where the bytes are not it: with half a surrogate pair, which UTF-8 cannot hold. */
    val original: String? = text.takeIf { it.any { ch -> ch.isSurrogate() } && bytes.decodeToString() != it }
}

private val TRUE = "true".encodeToByteArray()
private val FALSE = "false".encodeToByteArray()

internal actual fun multiplyHigh(x: Long, y: Long): Long = multiplyHighOfUnsigned(x, y)
