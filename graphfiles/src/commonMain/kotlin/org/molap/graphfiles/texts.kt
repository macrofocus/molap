/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graphfiles

/** The bytes of an XML file as UTF-8, from the encoding that it declares. */
internal fun xmlInUtf8(bytes: ByteArray): ByteArray {
    val utf8 = decodedXml(bytes)
    if (utf8 === bytes) try {
        val _ = bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        throw IllegalArgumentException("The file is not in UTF-8, and does not declare another encoding")
    }
    return utf8
}

private fun decodedXml(bytes: ByteArray): ByteArray {
    fun at(i: Int): Int = if (i < bytes.size) bytes[i].toInt() and 0xFF else -1
    // UTF-16, by its mark or by the "<" it starts with
    when {
        at(0) == 0xFE && at(1) == 0xFF -> return utf16(bytes, 2, isBigEndian = true)
        at(0) == 0xFF && at(1) == 0xFE -> return utf16(bytes, 2, isBigEndian = false)
        at(0) == 0 && at(1) == '<'.code -> return utf16(bytes, 0, isBigEndian = true)
        at(0) == '<'.code && at(1) == 0 -> return utf16(bytes, 0, isBigEndian = false)
    }
    val start = CharArray(minOf(bytes.size, 200)) { at(it).toChar() }.concatToString()
    if (!start.trimStart('\u00EF', '\u00BB', '\u00BF').startsWith("<?xml")) return bytes
    val encoding = Regex("encoding\\s*=\\s*[\"']([^\"']+)").find(start.substringBefore("?>"))?.groupValues?.get(1) ?: return bytes
    return when (encoding.lowercase()) {
        "utf-8", "utf8", "us-ascii", "ascii" -> bytes
        "iso-8859-1", "latin1", "latin-1", "windows-1252", "cp1252" -> latin1(bytes).encodeToByteArray()
        else -> throw IllegalArgumentException("A file in $encoding: only UTF-8, UTF-16 and ISO-8859-1 can be read")
    }
}

private fun utf16(bytes: ByteArray, from: Int, isBigEndian: Boolean): ByteArray = CharArray((bytes.size - from) / 2) { i ->
    val a = bytes[from + 2 * i].toInt() and 0xFF
    val b = bytes[from + 2 * i + 1].toInt() and 0xFF
    (if (isBigEndian) a shl 8 or b else b shl 8 or a).toChar()
}.concatToString().encodeToByteArray()

/** Windows-1252, which is what files that say ISO-8859-1 mostly are: the same but for 27 characters in place of controls. */
private fun latin1(bytes: ByteArray): String = CharArray(bytes.size) {
    val code = bytes[it].toInt() and 0xFF
    if (code in 0x80..0x9F) WINDOWS[code - 0x80] else code.toChar()
}.concatToString()

private const val WINDOWS = "\u20AC\u0081\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u0160\u2039\u0152\u008D\u017D\u008F" +
    "\u0090\u2018\u2019\u201C\u201D\u2022\u2013\u2014\u02DC\u2122\u0161\u203A\u0153\u009D\u017E\u0178"

/** The text of a file that does not say its encoding: UTF-8 if it is that, else ISO-8859-1. */
internal fun textOf(bytes: ByteArray): String =
    (try { bytes.decodeToString(throwOnInvalidSequence = true) } catch (_: CharacterCodingException) { latin1(bytes) }).removePrefix("\uFEFF")

/** Adds [text] to XML, in an attribute or between tags. What XML does not allow, controls and half characters, becomes \uFFFD. */
internal fun StringBuilder.appendXml(text: String): StringBuilder {
    var i = 0
    while (i < text.length) {
        val c = text[i++]
        when {
            c == '&' -> append("&amp;")
            c == '<' -> append("&lt;")
            c == '>' -> append("&gt;")
            c == '"' -> append("&quot;")
            // as such they would be read as a space in an attribute
            c == '\n' || c == '\r' || c == '\t' -> append("&#").append(c.code).append(';')
            c.isHighSurrogate() && i < text.length && text[i].isLowSurrogate() -> append(c).append(text[i++])
            c < ' ' || c.isSurrogate() || c == '\uFFFE' || c == '\uFFFF' -> append('\uFFFD')
            else -> append(c)
        }
    }
    return this
}
