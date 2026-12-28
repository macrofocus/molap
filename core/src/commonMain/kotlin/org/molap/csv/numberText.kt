/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import org.molap.convert.unsignedMultiplyHigh

/**
 * The text of a block of rows of the CSV writer, as each platform makes it fastest: UTF-8 written into an array kept from
 * block to block on the JVM and Kotlin/Native ([Utf8Text]), whose numbers are written here (Kotlin/Native's go through
 * snprintf, whose localeconv_l takes a lock all threads wait for); a StringBuilder in the browser and Node, whose texts
 * JavaScript joins and whose numbers it writes.
 *
 * @author Luc Girardin
 */
internal expect class CsvText(capacity: Int) {
    fun clear()

    /** Appends an ASCII character. */
    fun append(ascii: Char)
    fun append(field: CsvField)
    fun appendInt(value: Int)
    fun appendLong(value: Long)
    fun appendDouble(value: Double)
    fun appendBoolean(value: Boolean)

    /** Gives the text as UTF-8: the first bytes of an array, their number (the array written again after [clear]). */
    fun utf8(out: (ByteArray, Int) -> Unit)

    override fun toString(): String
}

/**
 * A text to append many times.
 *
 * @author Luc Girardin
 */
internal expect class CsvField(text: String)

/** The high 64 bits of the signed product: an instruction on the JVM, [multiplyHighOfUnsigned] elsewhere. */
internal expect fun multiplyHigh(x: Long, y: Long): Long

/**
 * [multiplyHigh] from the unsigned product: a negative factor, read as unsigned, is 2^64 too large, so the product is
 * the other factor times 2^64 too large.
 */
internal fun multiplyHighOfUnsigned(x: Long, y: Long): Long =
    unsignedMultiplyHigh(x, y) - (if (x < 0) y else 0L) - (if (y < 0) x else 0L)
