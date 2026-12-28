/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.xml

import org.molap.dataframe.InternalMolapApi

/**
 * A pull parser of XML read as UTF-8, for the parts of workbooks and for graph files: the start and end of the elements, their attributes and
 * the text between them, without building a tree. Comments, processing instructions and declarations are skipped, and
 * names are compared without their namespace prefix, as the writers use different ones (`row`, `x:row`).
 * An empty element (`<c r="A1"/>`) gives a [START] followed by an [END].
 *
 * @param isStrict whether to refuse what is not well-formed, an end tag of another element or a value without its quotes,
 *   rather than to make the best of it
 * @author Luc Girardin
 */
@InternalMolapApi
class XmlReader(private val bytes: ByteArray, private val isStrict: Boolean = false) {
    private var position = 0
    private val end = bytes.size

    /** The number of elements open after the current event: the depth of the element of a [START], of its parent after an [END]. */
    var depth = 0
        private set

    private var nameStart = 0
    private var nameEnd = 0
    private var emptyElement = false

    // The name ranges of the open elements, two ints each, if strict
    private var openNames = IntArray(if (isStrict) 32 else 0)

    // The name and value ranges of the attributes of the current START, four ints each
    private var attributes = IntArray(64)
    private var attributeCount = 0

    private var textStart = 0
    private var textEnd = 0
    private var cdata = false

    /** Moves to the next event: [START], [END], [TEXT] or [EOF]. */
    fun next(): Int {
        if (emptyElement) {
            emptyElement = false
            depth--
            return END
        }
        while (position < end) {
            if (bytes[position] != LT) {
                textStart = position
                position = indexOf(LT, position)
                textEnd = position
                cdata = false
                return TEXT
            }
            if (position + 1 >= end) break
            when (bytes[position + 1]) {
                SLASH -> {
                    position += 2
                    readName()
                    if (isStrict) checkEnd()
                    position = minOf(end, indexOf(GT, position) + 1)
                    depth--
                    return END
                }
                QUESTION -> position = skipPast("?>", position + 2)
                EXCLAMATION -> when {
                    startsWith("<!--", position) -> position = skipPast("-->", position + 4)
                    startsWith("<![CDATA[", position) -> {
                        textStart = position + 9
                        textEnd = indexOf("]]>", textStart)
                        position = minOf(end, textEnd + 3)
                        cdata = true
                        return TEXT
                    }
                    else -> position = skipDeclaration(position + 2)
                }
                else -> {
                    position++
                    readName()
                    if (isStrict && !isName(nameStart, nameEnd)) fail("<$name is no name of an element")
                    readAttributes()
                    if (isStrict) checkAttributes()
                    if (isStrict && !emptyElement) {
                        if (2 * depth == openNames.size) openNames = openNames.copyOf(4 * depth)
                        openNames[2 * depth] = nameStart
                        openNames[2 * depth + 1] = nameEnd
                    }
                    depth++
                    return START
                }
            }
        }
        position = end
        return EOF
    }

    /** The local name of the current element (of a [START] or an [END]). */
    val name: String get() = bytes.decodeToString(nameStart, nameEnd)

    /** Whether the local name of the current element (of a [START] or an [END]) is [name]. */
    fun isNamed(name: String): Boolean {
        if (nameEnd - nameStart != name.length) return false
        for (i in name.indices) {
            if (bytes[nameStart + i].toInt() != name[i].code) return false
        }
        return true
    }

    /** The value of the attribute of local name [name] of the current [START], null if it has none. */
    fun attribute(name: String): String? {
        val slot = slot(name)
        return if (slot < 0) null else decode(attributes[slot + 2], attributes[slot + 3], attribute = true)
    }

    /** The value of the attribute [name] as a non-negative integer, [default] if it has none or is not one. */
    fun intAttribute(name: String, default: Int): Int {
        val slot = slot(name)
        return if (slot < 0) default else parseInt(attributes[slot + 2], attributes[slot + 3], default)
    }

    /** Whether the attribute [name] is "1" or "true". */
    fun booleanAttribute(name: String): Boolean {
        val value = attribute(name) ?: return false
        return value == "1" || value == "true"
    }

    /** The column (from 0) of a cell reference such as "AB12" in the attribute [name], -1 if it has none. */
    fun columnAttribute(name: String): Int {
        val slot = slot(name)
        if (slot < 0) return -1
        var column = 0
        var at = attributes[slot + 2]
        val to = attributes[slot + 3]
        while (at < to) {
            val c = bytes[at].toInt()
            val letter = when (c) {
                in 'A'.code..'Z'.code -> c - 'A'.code
                in 'a'.code..'z'.code -> c - 'a'.code
                '$'.code -> { at++; continue }
                else -> break
            }
            column = column * 26 + letter + 1
            at++
        }
        return column - 1
    }

    /** The text of the current [TEXT]. */
    fun text(): String = if (cdata) bytes.decodeToString(textStart, textEnd) else decode(textStart, textEnd, attribute = false)

    /**
     * The text inside the current element, read to its end (whose [END] is then the current event): the text of the
     * elements inside it as well.
     */
    fun readText(): String {
        if (emptyElement) {
            next()
            return ""
        }
        val parent = depth - 1
        var first: String? = null
        var more: StringBuilder? = null
        while (true) {
            when (next()) {
                TEXT -> {
                    val text = text()
                    when {
                        first == null -> first = text
                        more == null -> more = StringBuilder(first).append(text)
                        else -> more.append(text)
                    }
                }
                END -> if (depth == parent) break
                EOF -> break
            }
        }
        return more?.toString() ?: first ?: ""
    }

    /** Reads to the end of the current element, skipping what is inside it. */
    fun skipElement() {
        val parent = depth - 1
        while (depth > parent) {
            if (next() == EOF) return
        }
    }

    private fun checkEnd() {
        val isOpen = depth > 0 && openNames[2 * depth - 1] - openNames[2 * depth - 2] == nameEnd - nameStart &&
            (0 until nameEnd - nameStart).all { bytes[openNames[2 * depth - 2] + it] == bytes[nameStart + it] }
        if (!isOpen) fail("</$name> ends no element that is open")
    }

    /** Whether the range can be a name: `<edgesource="a"` has lost a space. */
    private fun isName(start: Int, stop: Int): Boolean = start < stop && (start until stop).none { bytes[it] == EQUALS || bytes[it] == QUOTE || bytes[it] == APOSTROPHE || bytes[it] == LT }

    private fun checkAttributes() {
        for (i in 0 until attributeCount) {
            val from = attributes[4 * i]
            val to = attributes[4 * i + 1]
            if (!isName(from, to)) fail("an attribute of <$name> has no name")
            for (j in 0 until i) {
                val other = attributes[4 * j]
                val isSame = attributes[4 * j + 1] - other == to - from && (0 until to - from).all { bytes[other + it] == bytes[from + it] }
                // `id` and `xml:id` are two
                if (isSame && bytes[from - 1] != COLON && bytes[other - 1] != COLON) fail("the attribute ${bytes.decodeToString(from, to)} is there twice")
            }
        }
    }

    private fun fail(message: String): Nothing =
        throw IllegalArgumentException("Not well-formed XML in line ${1 + (0 until minOf(position, end)).count { bytes[it] == LF }}: $message")

    /** Where the attribute of the local [name] is: the one without a prefix if there are several (`id` and `xml:id`). */
    private fun slot(name: String): Int {
        var prefixed = -1
        for (i in 0 until attributeCount) {
            val slot = i * 4
            val from = attributes[slot]
            if (attributes[slot + 1] - from == name.length) {
                var equal = true
                for (k in name.indices) {
                    if (bytes[from + k].toInt() != name[k].code) {
                        equal = false
                        break
                    }
                }
                if (equal && bytes[from - 1] != COLON) return slot
                if (equal && prefixed < 0) prefixed = slot
            }
        }
        return prefixed
    }

    /** Reads the name at [position], keeping the range of its local part. */
    private fun readName() {
        var at = position
        var local = at
        while (at < end) {
            val b = bytes[at]
            if (b == GT || b == SLASH || isSpace(b)) break
            if (b == COLON) local = at + 1
            at++
        }
        nameStart = local
        nameEnd = at
        position = at
    }

    private fun readAttributes() {
        attributeCount = 0
        while (position < end) {
            val b = bytes[position]
            when {
                isSpace(b) -> position++
                b == GT -> {
                    position++
                    return
                }
                b == SLASH -> {
                    if (position + 1 < end && bytes[position + 1] == GT) {
                        position += 2
                        emptyElement = true
                        return
                    }
                    position++
                }
                else -> {
                    var at = position
                    var local = at
                    while (at < end && bytes[at] != EQUALS && !isSpace(bytes[at]) && bytes[at] != GT && bytes[at] != SLASH) {
                        if (bytes[at] == COLON) local = at + 1
                        at++
                    }
                    val localEnd = at
                    while (at < end && isSpace(bytes[at])) at++
                    if (at >= end || bytes[at] != EQUALS) {
                        if (isStrict && at < end) fail("the attribute ${bytes.decodeToString(local, localEnd)} has no value")
                        // An attribute without a value is not well-formed: skipped
                        position = maxOf(at, position + 1)
                        continue
                    }
                    at++
                    while (at < end && isSpace(bytes[at])) at++
                    if (at >= end) {
                        position = end
                        return
                    }
                    val quote = bytes[at]
                    val valueStart = at + 1
                    val valueEnd = if (quote == QUOTE || quote == APOSTROPHE) indexOf(quote, valueStart) else valueStart
                    if (isStrict && valueEnd < end && (quote != QUOTE && quote != APOSTROPHE || (valueStart until valueEnd).any { bytes[it] == LT }))
                        fail("the value of the attribute ${bytes.decodeToString(local, localEnd)} is not in quotes")
                    if (attributeCount * 4 == attributes.size) attributes = attributes.copyOf(attributes.size * 2)
                    val slot = attributeCount++ * 4
                    attributes[slot] = local
                    attributes[slot + 1] = localEnd
                    attributes[slot + 2] = valueStart
                    attributes[slot + 3] = valueEnd
                    position = minOf(end, valueEnd + 1)
                }
            }
        }
    }

    private fun isSpace(b: Byte): Boolean = b == SPACE || b == LF || b == TAB || b == CR

    private fun parseInt(from: Int, to: Int, default: Int): Int {
        var value = 0L
        var at = from
        while (at < to && isSpace(bytes[at])) at++
        if (at == to) return default
        while (at < to) {
            val digit = bytes[at] - '0'.code.toByte()
            if (digit !in 0..9) break
            value = value * 10 + digit
            if (value > Int.MAX_VALUE) return default
            at++
        }
        return if (at == from) default else value.toInt()
    }

    /**
     * The text between [from] and [to], its line breaks normalized and its character and entity references replaced; in
     * an attribute, tabs and line breaks become spaces, as XML wants.
     */
    private fun decode(from: Int, to: Int, attribute: Boolean): String {
        var special = false
        for (i in from until to) {
            val b = bytes[i]
            if (b == AMPERSAND || b == CR || (attribute && (b == LF || b == TAB))) {
                special = true
                break
            }
        }
        val text = bytes.decodeToString(from, to)
        if (!special) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\r' -> {
                    out.append(if (attribute) ' ' else '\n')
                    if (i + 1 < text.length && text[i + 1] == '\n') i++
                }
                attribute && (c == '\n' || c == '\t') -> out.append(' ')
                c == '&' -> {
                    val semicolon = text.indexOf(';', i + 1)
                    val reference = if (semicolon > i && semicolon - i <= 16) text.substring(i + 1, semicolon) else null
                    val replacement = reference?.let { reference(it) }
                    if (replacement == null) {
                        out.append(c)
                    } else {
                        out.append(replacement)
                        i = semicolon
                    }
                }
                else -> out.append(c)
            }
            i++
        }
        return out.toString()
    }

    private fun reference(name: String): String? = when {
        name == "lt" -> "<"
        name == "gt" -> ">"
        name == "amp" -> "&"
        name == "quot" -> "\""
        name == "apos" -> "'"
        name.startsWith("#") -> {
            val code = if (name.startsWith("#x") || name.startsWith("#X")) name.substring(2).toIntOrNull(16) else name.substring(1).toIntOrNull()
            when {
                code == null || code < 0 || code > 0x10FFFF -> null
                code < 0x10000 -> code.toChar().toString()
                else -> {
                    val offset = code - 0x10000
                    charArrayOf((0xD800 + (offset shr 10)).toChar(), (0xDC00 + (offset and 0x3FF)).toChar()).concatToString()
                }
            }
        }
        else -> null
    }

    private fun indexOf(b: Byte, from: Int): Int {
        var at = from
        while (at < end && bytes[at] != b) at++
        return at
    }

    private fun startsWith(text: String, at: Int): Boolean {
        if (at + text.length > end) return false
        for (i in text.indices) {
            if (bytes[at + i].toInt() != text[i].code) return false
        }
        return true
    }

    /** Where [text] starts from [from], the end if nowhere. */
    private fun indexOf(text: String, from: Int): Int {
        var at = from
        while (at < end) {
            if (startsWith(text, at)) return at
            at++
        }
        return end
    }

    private fun skipPast(text: String, from: Int): Int = minOf(end, indexOf(text, from) + text.length)

    /** Skips a declaration (`<!DOCTYPE ...>`), with the brackets of an internal subset. */
    private fun skipDeclaration(from: Int): Int {
        var at = from
        var brackets = 0
        while (at < end) {
            when (bytes[at]) {
                OPEN_BRACKET -> brackets++
                CLOSE_BRACKET -> brackets--
                GT -> if (brackets <= 0) return at + 1
            }
            at++
        }
        return end
    }

    companion object {
        const val START = 1
        const val END = 2
        const val TEXT = 3
        const val EOF = -1

        private const val LT = '<'.code.toByte()
        private const val GT = '>'.code.toByte()
        private const val SLASH = '/'.code.toByte()
        private const val QUESTION = '?'.code.toByte()
        private const val EXCLAMATION = '!'.code.toByte()
        private const val EQUALS = '='.code.toByte()
        private const val COLON = ':'.code.toByte()
        private const val QUOTE = '"'.code.toByte()
        private const val APOSTROPHE = '\''.code.toByte()
        private const val AMPERSAND = '&'.code.toByte()
        private const val OPEN_BRACKET = '['.code.toByte()
        private const val CLOSE_BRACKET = ']'.code.toByte()
        private const val SPACE = ' '.code.toByte()
        private const val CR = '\r'.code.toByte()
        private const val LF = '\n'.code.toByte()
        private const val TAB = '\t'.code.toByte()
    }
}
