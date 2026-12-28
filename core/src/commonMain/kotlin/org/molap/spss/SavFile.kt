/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.spss

/**
 * A data file of SPSS (.sav), the format in which the survey platforms export their responses (Qualtrics, SurveyMonkey,
 * Alchemer, LimeSurvey, Forsta...): a row per respondent, a column per variable, with the labels of the variables (the
 * text of the questions), the labels of their values (the answers of a scale, the categories of a segment) and their
 * missing values ("Don't know", "Not applicable").
 *
 * Read as the PSPP documentation of the format describes it: uncompressed or bytecode-compressed files, either byte
 * order, the long names of the variables, their measures, the encoding of the file (UTF-8 or Windows-1252); not the
 * zlib-compressed files (.zsav). The strings longer than 255 characters stay in their segments.
 *
 * @author Luc Girardin
 */
class SavFile(
    /** The label of the file, if any. */
    val label: String?,
    val variables: List<Variable>,
    /** The number of rows (respondents). */
    val rowCount: Int,
) {
    /** A variable: a column of numbers ([numbers]) or of strings ([strings]). */
    class Variable(
        /** The long name, e.g. Q2_1. */
        val name: String,
        /** The label, e.g. the text of the question, if any. */
        val label: String?,
        /** The labels of the values: of the numbers, or of the strings (keyed by their text). */
        val valueLabels: Map<Any, String>,
        /** The values declared missing, as numbers (or strings). */
        val missingValues: Set<Any>,
        /** The range declared missing, if any (numbers only). */
        val missingRange: ClosedFloatingPointRange<Double>?,
        /** 1 nominal, 2 ordinal, 3 scale, 0 unknown. */
        val measure: Int,
        /** The values of a numeric variable, NaN where system-missing; null for a string variable. */
        val numbers: DoubleArray?,
        /** The values of a string variable, trimmed of their trailing spaces; null for a numeric variable. */
        val strings: Array<String>?,
    ) {
        /** Whether the variable holds numbers, not texts. */
        val isNumeric: Boolean
            get() = numbers != null

        /** The value of the row [row] as a number, NaN when missing (system or declared). */
        fun number(row: Int): Double {
            val v = numbers?.get(row) ?: return Double.NaN
            if (v.isNaN() || v in missingValues) return Double.NaN
            val range = missingRange
            return if (range != null && v in range) Double.NaN else v
        }

        override fun toString(): String = name
    }

    /** The variable named [name], or null. */
    fun variable(name: String): Variable? = variables.firstOrNull { it.name.equals(name, ignoreCase = true) }

    companion object {
        /** The extension of the files, without the point. */
        const val EXTENSION = "sav"

        /** Whether [content] is a data file of SPSS (its first bytes "$FL2"; "$FL3" for the zlib-compressed ones). */
        fun isSav(content: ByteArray): Boolean =
            content.size >= 4 && content[0] == '$'.code.toByte() && content[1] == 'F'.code.toByte() && content[2] == 'L'.code.toByte() &&
                (content[3] == '2'.code.toByte() || content[3] == '3'.code.toByte())

        /** Reads a file from its [content]. */
        fun read(content: ByteArray): SavFile = SavReader(content).read()
    }
}

/** The reader of [SavFile], a pass over the records of the dictionary, then over the data. */
private class SavReader(private val bytes: ByteArray) {
    private var position = 0
    private var littleEndian = true

    /** A variable of the dictionary, as its record gives it: [width] 0 for a number, else the length of a string. */
    private class Raw(val shortName: String, val width: Int, val rawLabel: ByteArray?, val missing: List<ByteArray>, val missingCount: Int) {
        var name: String = shortName
        var label: String? = null
        var measure = 0
        val valueLabels = LinkedHashMap<Any, String>()

        /** The 8-byte segments of the row it takes. */
        val segments: Int
            get() = if (width == 0) 1 else (width + 7) / 8
    }

    fun read(): SavFile {
        require(bytes.size >= 176 && SavFile.isSav(bytes)) { "Not an SPSS data file" }
        require(bytes[3] != '3'.code.toByte()) { "The zlib-compressed SPSS files (.zsav) are not supported: save it uncompressed or compressed" }
        // The layout code, 2 or 3, tells the byte order
        position = 64
        littleEndian = true
        val layout = int()
        if (layout != 2 && layout != 3) littleEndian = false
        position = 68
        int() // nominal case size
        val compression = int()
        int() // weight index
        val caseCount = int()
        val bias = double()
        // After the bias, the date (9 bytes) and the time (8)
        position = 92 + 17
        val fileLabelBytes = slice(position, 64)
        position = 176

        // The dictionary: the variables (one record per 8-byte segment), their labels, the extensions
        val dictionary = ArrayList<Raw?>() // by segment, null for the continuations of a string
        var encoding: String? = null
        var characterCode = 0
        var longNames: String? = null
        var measures: IntArray? = null
        val pendingLabels = ArrayList<Pair<List<Pair<ByteArray, ByteArray>>, IntArray>>()
        loop@ while (true) {
            when (val type = int()) {
                2 -> {
                    val width = int()
                    val hasLabel = int()
                    val missingCount = int()
                    int() // print format
                    int() // write format
                    val name = slice(position, 8)
                    position += 8
                    val label = if (hasLabel == 1) {
                        val length = int()
                        slice(position, length).also { position += (length + 3) / 4 * 4 }
                    } else {
                        null
                    }
                    val missing = (0 until kotlin.math.abs(missingCount)).map { slice(position, 8).also { position += 8 } }
                    if (width == -1) {
                        dictionary.add(null)
                    } else {
                        dictionary.add(Raw(ascii(name).trimEnd(), width, label, missing, missingCount))
                    }
                }
                3 -> {
                    val count = int()
                    val labels = (0 until count).map {
                        val value = slice(position, 8)
                        position += 8
                        val length = bytes[position].toInt() and 0xFF
                        val label = slice(position + 1, length)
                        position += (length + 1 + 7) / 8 * 8
                        value to label
                    }
                    // Followed by the record of the variables they label
                    require(int() == 4) { "Value labels without their variables" }
                    val variableCount = int()
                    val indices = IntArray(variableCount) { int() - 1 }
                    pendingLabels.add(labels to indices)
                }
                6 -> {
                    val lines = int()
                    position += 80 * lines
                }
                7 -> {
                    val subtype = int()
                    val size = int()
                    val count = int()
                    val start = position
                    when (subtype) {
                        3 -> {
                            position = start + 7 * 4
                            characterCode = int()
                        }
                        11 -> measures = IntArray(count / 3) { readIntAt(start + it * 12) }
                        13 -> longNames = utf8(slice(start, size * count))
                        20 -> encoding = ascii(slice(start, size * count)).trim()
                    }
                    position = start + size * count
                }
                999 -> {
                    int()
                    break@loop
                }
                else -> throw IllegalArgumentException("Unknown record $type in the dictionary of the SPSS file")
            }
        }

        val utf8 = when {
            encoding != null -> encoding.uppercase().replace("-", "") == "UTF8"
            else -> characterCode == 65001
        }
        fun text(b: ByteArray): String = if (utf8) utf8(b) else windows1252(b)

        val variables = dictionary.filterNotNull()
        for (v in variables) v.label = v.rawLabel?.let { text(it).trimEnd() }
        // The long names, SHORT=Long separated by tabs
        longNames?.let { names ->
            val byShort = variables.associateBy { it.shortName.uppercase() }
            for (pair in names.split('\t')) {
                val i = pair.indexOf('=')
                if (i > 0) byShort[pair.substring(0, i).uppercase()]?.name = pair.substring(i + 1)
            }
        }
        measures?.let { m -> variables.forEachIndexed { i, v -> if (i < m.size) v.measure = m[i] } }
        for ((labels, indices) in pendingLabels) {
            for (index in indices) {
                val v = dictionary.getOrNull(index) ?: continue
                for ((value, label) in labels) {
                    val key: Any = if (v.width == 0) doubleOf(value) else text(value).trimEnd()
                    v.valueLabels[key] = text(label)
                }
            }
        }

        // The data, row by row
        val segmentsPerRow = dictionary.size
        val rows = if (caseCount >= 0) caseCount else Int.MAX_VALUE
        val numbers = variables.map { if (it.width == 0) DoubleArrayList() else null }
        val strings = variables.map { if (it.width > 0) ArrayList<String>() else null }
        val cells = Cells(compression, bias)
        val row = arrayOfNulls<ByteArray>(segmentsPerRow)
        var count = 0
        rowsLoop@ while (count < rows) {
            for (s in 0 until segmentsPerRow) {
                row[s] = cells.next() ?: if (s == 0) break@rowsLoop else throw IllegalArgumentException("The SPSS file ends within a row")
            }
            var segment = 0
            for ((i, v) in variables.withIndex()) {
                while (dictionary[segment] !== v) segment++
                if (v.width == 0) {
                    numbers[i]!!.add(cells.number(row[segment]!!))
                } else {
                    val joined = ByteArray(v.segments * 8)
                    for (k in 0 until v.segments) row[segment + k]!!.copyInto(joined, k * 8)
                    strings[i]!!.add(text(joined.copyOf(v.width)).trimEnd())
                }
                segment += v.segments
            }
            count++
        }

        val result = variables.mapIndexed { i, v ->
            val missing = if (v.width == 0) {
                val values = v.missing.map { doubleOf(it) }
                // -2: a range; -3: a range and a value
                when (v.missingCount) {
                    -2 -> emptySet()
                    -3 -> setOf(values[2])
                    else -> values.toSet()
                }
            } else {
                v.missing.map { text(it).trimEnd() }.toSet()
            }
            val range = if (v.width == 0 && v.missingCount <= -2) {
                val values = v.missing.map { doubleOf(it) }
                values[0]..values[1]
            } else {
                null
            }
            SavFile.Variable(
                v.name, v.label, v.valueLabels, missing, range, v.measure,
                numbers[i]?.toArray(), strings[i]?.toTypedArray(),
            )
        }
        return SavFile(text(fileLabelBytes).trim().takeIf { it.isNotEmpty() }, result, count)
    }

    /** The cells of the data, 8 bytes each, uncompressed or decoded from the bytecode. */
    private inner class Cells(private val compression: Int, private val bias: Double) {
        private val commands = ByteArray(8)
        private var command = 8

        /** The next cell, null at the end of the data. */
        fun next(): ByteArray? {
            if (compression == 0) {
                if (position + 8 > bytes.size) return null
                return slice(position, 8).also { position += 8 }
            }
            require(compression == 1) { "The zlib-compressed SPSS files (.zsav) are not supported" }
            while (true) {
                if (command == 8) {
                    if (position + 8 > bytes.size) return null
                    bytes.copyInto(commands, 0, position, position + 8)
                    position += 8
                    command = 0
                }
                when (val code = commands[command++].toInt() and 0xFF) {
                    0 -> continue
                    252 -> return null
                    253 -> {
                        if (position + 8 > bytes.size) return null
                        return slice(position, 8).also { position += 8 }
                    }
                    254 -> return SPACES
                    255 -> return SYSTEM_MISSING
                    // A number from 1 - bias to 251 - bias, written as the 8 bytes of a double
                    else -> return bytesOf(code - bias)
                }
            }
        }

        /** The number of a cell [next] returned. */
        fun number(cell: ByteArray): Double = when {
            cell === SYSTEM_MISSING -> Double.NaN
            else -> doubleOf(cell).let { if (it == -Double.MAX_VALUE) Double.NaN else it }
        }
    }

    private fun int(): Int = readIntAt(position).also { position += 4 }

    private fun readIntAt(at: Int): Int {
        val b0 = bytes[at].toInt() and 0xFF
        val b1 = bytes[at + 1].toInt() and 0xFF
        val b2 = bytes[at + 2].toInt() and 0xFF
        val b3 = bytes[at + 3].toInt() and 0xFF
        return if (littleEndian) b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24) else b3 or (b2 shl 8) or (b1 shl 16) or (b0 shl 24)
    }

    private fun double(): Double = doubleOf(slice(position, 8)).also { position += 8 }

    private fun doubleOf(b: ByteArray): Double {
        var bits = 0L
        for (i in 0 until 8) {
            val byte = (if (littleEndian) b[i] else b[7 - i]).toLong() and 0xFF
            bits = bits or (byte shl (8 * i))
        }
        return Double.fromBits(bits)
    }

    private fun bytesOf(value: Double): ByteArray {
        val bits = value.toRawBits()
        return ByteArray(8) { i -> (bits ushr (8 * (if (littleEndian) i else 7 - i))).toByte() }
    }

    private fun slice(at: Int, length: Int): ByteArray = bytes.copyOfRange(at, at + length)

    private companion object {
        val SPACES = ByteArray(8) { ' '.code.toByte() }
        val SYSTEM_MISSING = ByteArray(8)

        fun ascii(b: ByteArray): String = CharArray(b.size) { (b[it].toInt() and 0xFF).toChar() }.concatToString()

        fun utf8(b: ByteArray): String = b.decodeToString()

        /** Windows-1252: Latin-1 with the printable characters of 0x80–0x9F. */
        fun windows1252(b: ByteArray): String = CharArray(b.size) {
            val c = b[it].toInt() and 0xFF
            if (c in 0x80..0x9F) CP1252[c - 0x80] else c.toChar()
        }.concatToString()

        val CP1252 = charArrayOf(
            '€', '\u0081', '‚', 'ƒ', '„', '…', '†', '‡', 'ˆ', '‰', 'Š', '‹', 'Œ', '\u008D', 'Ž', '\u008F',
            '\u0090', '‘', '’', '“', '”', '•', '–', '—', '˜', '™', 'š', '›', 'œ', '\u009D', 'ž', 'Ÿ',
        )
    }
}

/** A growing array of doubles. */
private class DoubleArrayList {
    private var values = DoubleArray(64)
    private var size = 0

    fun add(value: Double) {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = value
    }

    fun toArray(): DoubleArray = values.copyOf(size)
}
