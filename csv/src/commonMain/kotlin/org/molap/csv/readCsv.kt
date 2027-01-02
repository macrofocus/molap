/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import kotlinx.io.Source
import kotlinx.io.readString
import org.molap.convert.AutoConverter
import org.molap.convert.BasicAutoConverter
import org.molap.convert.TypeConverter
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.NullMask
import org.molap.dataframe.inBlocksOfRows
import org.molap.dataframe.joinTexts
import org.molap.dataframe.DistinctTexts
import org.molap.dataframe.InternalMolapApi
import org.molap.dataframe.mapInParallel
import org.molap.dataframe.SimpleDataFrame
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.convert.NumberText.NOT_AN_INT
import org.molap.convert.NumberText.isLong
import org.molap.convert.NumberText.parseDouble
import org.molap.convert.NumberText.parseInt
import org.molap.convert.NumberText.parseLong
import org.molap.importer.DataFrameReader
import kotlin.jvm.JvmOverloads
import kotlin.reflect.KClass

/**
 * Reads delimited text (RFC 4180 CSV, or tab-delimited with [delimiter] = '\t'): the first record holds the column
 * names, quoted fields may contain delimiters, line breaks and doubled quotes, and empty fields are null. The column
 * types are inferred by [autoConverter].
 *
 * The values are held in a column store ([ColumnStoreDataFrame.readCsv]: numbers unboxed, strings in dictionaries)
 * whose cells can be changed ([MutableColumnStoreDataFrame]).
 */
@JvmOverloads
fun DataFrame.Companion.readCsv(
    text: String,
    delimiter: Char = ',',
    autoConverter: AutoConverter? = BasicAutoConverter(),
): DataFrame<Int, String, Any?> = MutableColumnStoreDataFrame(ColumnStoreDataFrame.readCsv(text, delimiter, autoConverter))

/** Reads delimited text as [DataFrame.readCsv] did before the column stores: held row by row, boxed (to compare). */
internal fun readCsvAsRows(text: String, delimiter: Char = ',', autoConverter: AutoConverter? = BasicAutoConverter()): DataFrame<Int, String, Any?> =
    SimpleDataFrame(CsvDataFrameReader(parseDelimited(text, delimiter)), autoConverter)

/** As [readCsv] of a string, from a [source] read to its end. */
@JvmOverloads
fun DataFrame.Companion.readCsv(
    source: Source,
    delimiter: Char = ',',
    autoConverter: AutoConverter? = BasicAutoConverter(),
): DataFrame<Int, String, Any?> = readCsv(source.readString(), delimiter, autoConverter)

/**
 * Reads the delimited text of the Java applications: a row of column names, then a row of column types (Double,
 * Integer, String, Color, ...), then the data. A column of type String keeps its values as text (codes such as "0800",
 * which would be numbers); the types of the others are inferred by [autoConverter] rather than taken from the type row,
 * which may name types unknown here. [hasTypeRow] tells such text from other.
 */
@JvmOverloads
fun DataFrame.Companion.readTypedText(
    text: String,
    delimiter: Char = '\t',
    autoConverter: AutoConverter? = BasicAutoConverter(),
): DataFrame<Int, String, Any?> = MutableColumnStoreDataFrame(readColumns(text, delimiter, autoConverter, skipTypes = true))

/**
 * Whether the second record of delimited [text] names the types of its columns, as the Java applications wrote and
 * read it (their user guides: "an optional second header line"): each of its fields empty or the name of a type
 * (Double, Integer, String, Color..., possibly followed by a "[format]", or a Java class name), at least two of them
 * (one in text of one column). Then [readTypedText] reads it.
 */
fun hasTypeRow(text: String, delimiter: Char): Boolean {
    val reader = RecordReader(text.toCharArray(), delimiter)
    var columns = 0
    while (reader.next()) if (reader.hasField()) {
        columns = reader.fieldCount
        break
    }
    while (reader.next()) if (reader.hasField()) {
        val types = (0 until reader.fieldCount).mapNotNull { reader.string(it)?.trim()?.takeIf { type -> type.isNotEmpty() } }
        return types.size >= minOf(2, columns) && types.all { isTypeName(it) }
    }
    return false
}

/** The type names of the column type row written by the Java applications, possibly followed by a "[format]". */
private val TYPE_NAMES = setOf(
    "Double", "Float", "Long", "Integer", "Short", "Byte", "BigDecimal", "Boolean", "String", "StringBuffer", "Date", "Vector", "Color",
)

private val JAVA_CLASS_NAME = Regex("([a-z_][A-Za-z0-9_]*\\.)+[A-Z][A-Za-z0-9_$]*")

private fun typeName(text: String?): String? = text?.substringBefore('[')?.trim()

private fun isTypeName(text: String): Boolean {
    val type = typeName(text)!!
    // Other types were given by their Java class name
    return type in TYPE_NAMES || JAVA_CLASS_NAME.matches(type)
}

/** The delimiter of a delimited text file: tab for .txt/.tsv/.tab, comma otherwise. */
fun delimiterForFileName(name: String): Char = when (name.substringAfterLast('.', "").lowercase()) {
    "txt", "tsv", "tab" -> '\t'
    else -> ','
}

/**
 * The delimiter of a CSV file whose separator is not known: the one of ',', ';', tab and '|' that its first line (the
 * column names, where decimal commas are rare) has most often outside quotes, ',' when it has none of them. The
 * separator of the semicolon-separated files of the European versions of Excel, which the Java applications read.
 */
fun detectCsvDelimiter(text: String): Char {
    val counts = mutableMapOf(',' to 0, ';' to 0, '\t' to 0, '|' to 0)
    var quoted = false
    // The first record: a quoted field may span lines
    for (c in text) {
        when {
            c == '"' -> quoted = !quoted
            !quoted && (c == '\n' || c == '\r') -> break
            !quoted && c in counts -> counts[c] = counts.getValue(c) + 1
        }
    }
    val (delimiter, count) = counts.entries.maxBy { it.value }
    return if (count > 0 && count > counts.getValue(',')) delimiter else ','
}

/** Splits [text] into records of fields. A trailing line break does not start an extra record. */
internal fun parseDelimited(text: String, delimiter: Char): List<List<String?>> {
    val records = ArrayList<List<String?>>()
    var record = ArrayList<String?>()
    val field = StringBuilder()
    var quoted = false
    var wasQuoted = false
    var i = 0
    // Skip a byte order mark
    if (text.isNotEmpty() && text[0] == '\uFEFF') {
        i = 1
    }

    fun endField() {
        record.add(if (field.isEmpty() && !wasQuoted) null else field.toString())
        field.clear()
        wasQuoted = false
    }

    fun endRecord() {
        endField()
        if (record.size > 1 || record[0] != null) {
            records.add(record)
        }
        record = ArrayList()
    }

    while (i < text.length) {
        val c = text[i]
        if (quoted) {
            if (c == '"') {
                if (i + 1 < text.length && text[i + 1] == '"') {
                    field.append('"')
                    i++
                } else {
                    quoted = false
                }
            } else {
                field.append(c)
            }
        } else {
            when (c) {
                '"' -> if (field.isEmpty()) {
                    quoted = true
                    wasQuoted = true
                } else {
                    field.append(c)
                }
                delimiter -> endField()
                '\r' -> {
                    endRecord()
                    if (i + 1 < text.length && text[i + 1] == '\n') {
                        i++
                    }
                }
                '\n' -> endRecord()
                else -> field.append(c)
            }
        }
        i++
    }
    if (field.isNotEmpty() || wasQuoted || record.isNotEmpty()) {
        endRecord()
    }
    return records
}

/** Feeds parsed records to [SimpleDataFrame]: all columns are strings, to be converted by its [AutoConverter]. */
private class CsvDataFrameReader(records: List<List<String?>>) : DataFrameReader {
    private val header: List<String?> = records.firstOrNull() ?: emptyList()
    private val rows: List<List<String?>> = if (records.isEmpty()) emptyList() else records.subList(1, records.size)

    override val columnCount: Int = header.size

    override fun getColumnName(column: Int): Any? = header[column]

    override fun getClass(column: Int): KClass<*> = String::class

    override val rowCount: Int = -1

    override var row: Int = -1
        private set

    override var column: Int = -1
        private set

    override fun nextRow() {
        row++
        column = -1
    }

    override fun nextColumn(): Any? {
        column++
        return rows[row].getOrNull(column)
    }

    override fun hasMoreRow(): Boolean = row + 1 < rows.size

    override fun hasMoreColumn(): Boolean = row in rows.indices && column + 1 < columnCount

    override fun close() {
    }

    override val lineNumber: Int
        get() = -1

    override val isHasClassHeader: Boolean
        get() = false
}

// ---------------------------------------------------------------------------------------------------------------------
// Columnar reading

/**
 * Reads delimited text as [readCsv] does (RFC 4180, the first record the names of the columns, empty fields null, the
 * types inferred as by [BasicAutoConverter]) into a [ColumnStoreDataFrame]: the fields located column by column, the
 * numbers parsed from the text straight into unboxed arrays (no string per field), the strings held in dictionaries.
 * Several times faster than [readCsv] and a fraction of its memory; immutable.
 *
 * Integers are Int, Long when one does not fit (identifiers keep all their digits), Double when one does not fit a Long
 * either (which keeps about 16 digits); decimals Double; the other columns are passed to [autoConverter]
 * (booleans, dates, geometries) or kept as strings if null.
 */
@JvmOverloads
fun ColumnStoreDataFrame.Companion.readCsv(
    text: String,
    delimiter: Char = ',',
    autoConverter: AutoConverter? = BasicAutoConverter(),
): ColumnStoreDataFrame<Int, String> = readColumns(text, delimiter, autoConverter, skipTypes = false)

/**
 * As [readCsv] of a string, from the characters of the text in an array, which the reading does not change, nor keeps
 * once read: for a caller that has them already (the C library, decoding a file's bytes), saving a string and its copy.
 */
@JvmOverloads
fun ColumnStoreDataFrame.Companion.readCsv(
    text: CharArray,
    delimiter: Char = ',',
    autoConverter: AutoConverter? = BasicAutoConverter(),
): ColumnStoreDataFrame<Int, String> = readColumns(text, delimiter, autoConverter, skipTypes = false)

/**
 * As [readCsv] of a string, only the [columns] of these names, in this order: the others are neither converted nor kept,
 * which reads a wide file, or one with long texts, in a fraction of the time. The types are those of the whole text.
 *
 * @throws IllegalArgumentException if the text has no column of one of the names
 */
@JvmOverloads
fun ColumnStoreDataFrame.Companion.readCsv(
    text: String,
    columns: Collection<String>,
    delimiter: Char = ',',
    autoConverter: AutoConverter? = BasicAutoConverter(),
): ColumnStoreDataFrame<Int, String> = readColumns(charsOf(text), delimiter, autoConverter, skipTypes = false, columns)

/** As [readCsv] of the characters of the text, only the [columns] of these names, in this order. */
@JvmOverloads
fun ColumnStoreDataFrame.Companion.readCsv(
    text: CharArray,
    columns: Collection<String>,
    delimiter: Char = ',',
    autoConverter: AutoConverter? = BasicAutoConverter(),
): ColumnStoreDataFrame<Int, String> = readColumns(text, delimiter, autoConverter, skipTypes = false, columns)

/** The column store of delimited text, the record after the names left out if [skipTypes] (the types of the columns). */
private fun readColumns(text: String, delimiter: Char, autoConverter: AutoConverter?, skipTypes: Boolean): ColumnStoreDataFrame<Int, String> =
    // read from an array: String.get checks its encoding and bounds at every character
    readColumns(charsOf(text), delimiter, autoConverter, skipTypes)

/** The names of the columns of a [header], each once. */
private fun namesOf(header: List<String?>): List<String> {
    val names = ArrayList<String>()
    val unique = HashSet<String>()
    for (i in header.indices) {
        var name = header[i] ?: i.toString()
        while (!unique.add(name)) name = "$name-0"
        names.add(name)
    }
    return names
}

private fun readColumns(text: CharArray, delimiter: Char, autoConverter: AutoConverter?, skipTypes: Boolean, columns: Collection<String>? = null): ColumnStoreDataFrame<Int, String> {
    val fields = splitColumns(text, delimiter, skipTypes) { header ->
        val names = namesOf(header)
        columns?.distinct()?.map { name ->
            names.indexOf(name).also { require(it >= 0) { "No column '$name'; the columns are ${names.joinToString()}" } }
        } ?: names.indices.toList()
    }
    val all = namesOf(fields.header)
    val names = fields.selected.map { all[it] }
    // the columns converted in parallel on the JVM, unless by a converter that may not be shared between threads
    // (BasicAutoConverter makes its converters at each call)
    val indices = names.indices.toList()
    // the columns the type row says are text kept as text
    val textual = { c: Int -> typeName(fields.types.getOrNull(fields.selected[c])).let { it == "String" || it == "StringBuffer" } }
    val convert = { c: Int -> convertColumn(fields.column(c), if (textual(c)) null else autoConverter) }
    val converted = if (autoConverter == null || autoConverter::class == BasicAutoConverter::class) indices.mapInParallel(convert) else indices.map(convert)
    return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, fields.rowCount - 1), names.indices.map { c -> names[c] to converted[c] })
}

/** As [readCsv] of a string, from a [source] read to its end. */
@JvmOverloads
fun ColumnStoreDataFrame.Companion.readCsv(
    source: Source,
    delimiter: Char = ',',
    autoConverter: AutoConverter? = BasicAutoConverter(),
): ColumnStoreDataFrame<Int, String> = readCsv(source.readString(), delimiter, autoConverter)

/**
 * The fields of a column of delimited text in the [parts] read one by one: where each is in the [text] (the starts of
 * the [column] until its ends), or, for a quoted one, its value in [quoted] (start -2 - its position there); a start of
 * -1 for an empty field (null).
 */
private class FieldColumn(val text: CharArray, val column: Int, val parts: List<SplitRecords>, val quoted: List<String>) {
    /** Where the rows of each part begin, then how many rows there are. */
    val offsets = IntArray(parts.size + 1).also { for (k in parts.indices) it[k + 1] = it[k] + parts[k].rows }
    val size: Int get() = offsets[parts.size]
}

/** The fields of the [selected] columns of delimited text (their positions in the [header]), column by column, in [parts] one after the other. */
private class SplitColumns(
    val text: CharArray,
    val header: List<String?>,
    /** The type row, when read ([readTypedText]); else empty. */
    val types: List<String?>,
    val selected: List<Int>,
    private val parts: List<SplitRecords>,
    private val quoted: List<String>,
) {
    val rowCount: Int = parts.sumOf { it.rows }
    /** The fields of the [c]-th selected column. */
    fun column(c: Int) = FieldColumn(text, c, parts, quoted)
}

/**
 * Reads the records of delimited text one by one, as [parseDelimited] splits them: the fields of the current record
 * where they are in the text ([starts] until [ends], -1 for an empty one, -2 - n for the n-th [quoted] one).
 */
private class RecordReader(val text: CharArray, private val delimiter: Char, from: Int = 0, to: Int = text.size) {
    private var i = if (from == 0 && text.isNotEmpty() && text[0] == '\uFEFF') 1 else from
    private val length = to

    /** Where the next record begins. */
    val position: Int get() = i
    private val quotedField = StringBuilder()
    val quoted = ArrayList<String>()
    var starts = IntArray(16)
        private set
    var ends = IntArray(16)
        private set
    var fieldCount = 0
        private set

    private fun addField(start: Int, end: Int) {
        if (fieldCount == starts.size) {
            starts = starts.copyOf(fieldCount * 2)
            ends = ends.copyOf(fieldCount * 2)
        }
        starts[fieldCount] = start
        ends[fieldCount] = end
        fieldCount++
    }

    /** Reads the next record; false at the end of the text. */
    fun next(): Boolean {
        fieldCount = 0
        if (i >= length) return false
        val text = text
        val length = length
        val delimiter = delimiter
        var i = i
        while (true) {
            if (i < length && text[i] == '"') {
                // quoted: delimiters, line breaks and doubled quotes inside; what follows the closing quote appended
                quotedField.setLength(0)
                i++
                while (i < length) {
                    val c = text[i]
                    if (c == '"') {
                        if (i + 1 < length && text[i + 1] == '"') { quotedField.append('"'); i += 2 } else { i++; break }
                    } else { quotedField.append(c); i++ }
                }
                while (i < length) {
                    val c = text[i]
                    if (c == delimiter || c == '\n' || c == '\r') break
                    quotedField.append(c)
                    i++
                }
                quoted.add(quotedField.toString())
                addField(-1 - quoted.size, 0)
            } else {
                val start = i
                while (i < length) {
                    val c = text[i]
                    if (c == delimiter || c == '\n' || c == '\r') break
                    i++
                }
                if (i == start) addField(-1, 0) else addField(start, i)
            }
            if (i >= length) break
            val c = text[i]
            i++
            if (c == delimiter) continue
            if (c == '\r' && i < length && text[i] == '\n') i++
            break
        }
        this.i = i
        return true
    }

    /**
     * Whether the record is not a blank line, as [parseDelimited] has it: a record of several fields, all empty
     * (",,,"), is a row of nulls.
     */
    fun hasField(): Boolean = fieldCount > 1 || starts[0] != -1

    fun string(f: Int): String? {
        val start = starts[f]
        return when {
            start >= 0 -> text.concatToString(start, ends[f])
            start == -1 -> null
            else -> quoted[-2 - start]
        }
    }
}

/** Splits [text] into the fields of each column that [select] gives of the header, as [parseDelimited]; blank lines left out. */
private fun splitColumns(text: CharArray, delimiter: Char, skipTypes: Boolean, select: (header: List<String?>) -> List<Int>): SplitColumns {
    val reader = RecordReader(text, delimiter)
    var header: List<String?> = emptyList()
    while (reader.next()) {
        if (reader.hasField()) {
            header = (0 until reader.fieldCount).map { reader.string(it) }
            break
        }
    }
    val selected = select(header)
    val positions = selected.toIntArray()
    var types: List<String?> = emptyList()
    if (skipTypes) {
        while (reader.next()) if (reader.hasField()) {
            types = (0 until reader.fieldCount).map { reader.string(it) }
            break
        }
    }
    // a large text without quotes after the names (no line break inside a field) split at line breaks into chunks
    // read in parallel on the JVM, then put end to end
    val from = reader.position
    val chunks = if (text.size - from >= PARALLEL_SPLIT) chunkBounds(text, from, minOf(PARALLEL_CHUNKS, (text.size - from) / CHUNK_CHARS)) else null
    // each chunk looked for a quote, then split if it has none: all split unless one has a quote
    val split = if (chunks != null && chunks.size > 2) (0 until chunks.size - 1).toList().mapInParallel { k ->
        if (hasQuote(text, chunks[k], chunks[k + 1])) null
        else splitRecords(RecordReader(text, delimiter, chunks[k], chunks[k + 1]), positions, chunks[k + 1] - chunks[k])
    } else null
    // the parts as they are, the columns read from them: not put end to end in arrays of the whole text
    if (split != null && split.all { it != null }) return SplitColumns(text, header, types, selected, split.map { it!! }.filter { it.rows > 0 }.ifEmpty { listOf(split[0]!!) }, reader.quoted)
    val part = splitRecords(reader, positions, text.size)
    return SplitColumns(text, header, types, selected, part.parts(NUMBER_CHUNK), reader.quoted)
}

/**
 * The characters of [string] in an array: a large one copied in pieces on several threads on the JVM (a quarter of the
 * time of parsing a CSV of 6 MB), at once elsewhere (into a range of an array, the copy is 10 times slower on
 * Kotlin/Wasm).
 */
internal expect fun charsOf(string: String): CharArray

/** Whether text[from until to] holds a double quote. */
private fun hasQuote(text: CharArray, from: Int, to: Int): Boolean {
    val found = BooleanArray(1)
    inBlocks(from, to, 4096) { a, b -> if (!found[0]) for (i in a until b) if (text[i] == '"') { found[0] = true; break } }
    return found[0]
}

/** [block] over the rows of a chunk, blocks of them one after the other ([inBlocksOfRows]). */
@OptIn(InternalMolapApi::class)
private fun inBlocks(from: Int, to: Int, size: Int, block: (from: Int, to: Int) -> Unit) = inBlocksOfRows(from, to, size, block)

/** Texts from this many characters split into chunks read in parallel, at most [PARALLEL_CHUNKS]. */
internal const val PARALLEL_SPLIT = 1 shl 20
internal const val PARALLEL_CHUNKS = 64

/** The characters of a chunk at least, but in a text of more than [PARALLEL_CHUNKS] of them: some 8000 rows of a few columns. */
private const val CHUNK_CHARS = 1 shl 18

/** The fields of [rows] records from the one at [first] on, column by column. */
private class SplitRecords(val starts: Array<IntArray>, val ends: Array<IntArray>, val first: Int, val rows: Int) {
    /** These records in parts of at least [size] of them, 64 at most, read in parallel. */
    fun parts(size: Int): List<SplitRecords> {
        val count = if (rows >= 2 * size) minOf(64, rows / size) else 1
        fun bound(k: Int) = (k.toLong() * rows / count).toInt()
        return List(count) { SplitRecords(starts, ends, first + bound(it), bound(it + 1) - bound(it)) }
    }
}

/** The fields at the [positions] of the records the [reader] reads (of about [length] characters), the records with no field left out. */
private fun splitRecords(reader: RecordReader, positions: IntArray, length: Int): SplitRecords {
    val columnCount = positions.size
    var capacity = maxOf(16, length / maxOf(1, 6 * maxOf(1, columnCount)))
    var starts = Array(columnCount) { IntArray(capacity) }
    var ends = Array(columnCount) { IntArray(capacity) }
    var rows = 0
    while (reader.next()) {
        if (!reader.hasField()) continue
        if (rows == capacity) {
            capacity *= 2
            starts = Array(columnCount) { starts[it].copyOf(capacity) }
            ends = Array(columnCount) { ends[it].copyOf(capacity) }
        }
        val present = reader.fieldCount
        val recordStarts = reader.starts
        val recordEnds = reader.ends
        for (c in positions.indices) {
            val position = positions[c]
            if (position < present) {
                starts[c][rows] = recordStarts[position]
                ends[c][rows] = recordEnds[position]
            } else starts[c][rows] = -1
        }
        rows++
    }
    return SplitRecords(starts, ends, 0, rows)
}

/**
 * The bounds of up to [count] chunks of text[from until text.size], each but the last ending just after a line feed:
 * from, the ends of the chunks, text.size.
 */
private fun chunkBounds(text: CharArray, from: Int, count: Int): IntArray {
    val bounds = ArrayList<Int>()
    bounds.add(from)
    val size = (text.size - from) / count + 1
    var at = from
    while (true) {
        var end = at + size
        if (end >= text.size) break
        while (end < text.size && text[end - 1] != '\n') end++
        if (end >= text.size) break
        bounds.add(end)
        at = end
    }
    bounds.add(text.size)
    return bounds.toIntArray()
}

/** The fields of a column as a column of the type they all fit, as [BasicAutoConverter] infers it. */
private fun convertColumn(fields: FieldColumn, autoConverter: AutoConverter?): DataColumn<*> {
    val n = fields.size
    // the numbers parsed here as BasicAutoConverter would; any other converter given every column, in order
    if (autoConverter != null && autoConverter::class == BasicAutoConverter::class) numbers(fields)?.let { return it }
    // the distinct values, each made a string once; the converter (booleans, dates, geometries…) given only them: it
    // decides on all the values of the column, and converts each by itself
    val (codes, distinct) = codesOf(fields)
    var type: KClass<*> = String::class
    var converted: Array<Any?>? = null
    if (autoConverter != null) {
        val values = arrayOfNulls<Any?>(distinct.size)
        for (d in distinct.indices) values[d] = distinct[d]
        autoConverter.convert(object : TypeConverter.Input {
            override fun getType(): KClass<*> = String::class
            override fun get(index: Int): Any? = distinct[index]
            override fun size(): Int = distinct.size
        }, object : TypeConverter.Output {
            override fun setType(type: KClass<*>?) {
                if (type != null) setColumnType(type)
            }
            override fun set(index: Int, value: Any?) { values[index] = value }
            private fun setColumnType(t: KClass<*>) { type = t }
        })
        if (type != String::class) converted = values
    }
    if (converted == null) {
        // as DataColumnBuilder: in a dictionary unless more than half of the values are distinct
        return if (distinct.size <= n / 2 + 1) DictionaryColumn(codes, distinct, String::class)
        else DataColumnBuilder(String::class, n).apply { for (r in 0 until n) add(if (codes[r] < 0) null else distinct[codes[r]]) }.build()
    }
    return DataColumnBuilder(type, n, lenient = true).apply { for (r in 0 until n) add(if (codes[r] < 0) null else converted[codes[r]]) }.build()
}

/**
 * The fields of the column as integers if they all are, else as decimals if they all are (blank ones null), else null:
 * each field parsed once, in the text where not quoted; in chunks of the rows, in parallel on the JVM, then put end to
 * end.
 */
private fun numbers(fields: FieldColumn): DataColumn<*>? {
    val n = fields.size
    val indices = fields.parts.indices.toList()
    val parts = indices.mapInParallel { k -> NumberChunk(fields, fields.parts[k]).also { it.read() } }
    if (parts.any { it.failed } || parts.none { it.hasValue }) return null
    val offsets = fields.offsets
    val nulls = if (parts.all { it.nulls == null }) null else if (parts.size == 1) parts[0].nulls else BooleanArray(n).also { all ->
        for (k in parts.indices) parts[k].nulls?.copyInto(all, offsets[k])
    }
    val mask = nulls?.let { flags -> NullMask.of(n) { flags[it] } }
    if (parts.all { it.ints != null }) {
        if (parts.size == 1) return IntColumn(parts[0].ints!!, mask)
        val ints = IntArray(n)
        indices.mapInParallel { k -> parts[k].ints!!.copyInto(ints, offsets[k]) }
        return IntColumn(ints, mask)
    }
    if (parts.all { it.doubles == null }) {
        if (parts.size == 1) return LongColumn(parts[0].longs!!, mask)
        val longs = LongArray(n)
        indices.mapInParallel { k ->
            val ints = parts[k].ints
            val at = offsets[k]
            if (ints != null) inBlocks(0, ints.size, 1024) { a, b -> for (r in a until b) longs[at + r] = ints[r].toLong() } else parts[k].longs!!.copyInto(longs, at)
        }
        return LongColumn(longs, mask)
    }
    if (parts.size == 1) return DoubleColumn(parts[0].doubles!!, mask)
    val doubles = DoubleArray(n)
    indices.mapInParallel { k ->
        val ints = parts[k].ints
        val longs = parts[k].longs
        val at = offsets[k]
        if (ints != null) inBlocks(0, ints.size, 1024) { a, b -> for (r in a until b) doubles[at + r] = ints[r].toDouble() }
        else if (longs != null) inBlocks(0, longs.size, 1024) { a, b -> for (r in a until b) doubles[at + r] = longs[r].toDouble() }
        else parts[k].doubles!!.copyInto(doubles, at)
    }
    return DoubleColumn(doubles, mask)
}

/** The rows a part of the records has at least, where they are read in several. */
private const val NUMBER_CHUNK = 8192

/** The numbers of a [part] of the [fields]: integers ([ints], [longs] if one does not fit an Int) if all are, else decimals ([doubles]); [failed] if a field is not a number. */
private class NumberChunk(private val fields: FieldColumn, private val part: SplitRecords) {
    var ints: IntArray? = IntArray(part.rows)
        private set
    var longs: LongArray? = null
        private set
    var doubles: DoubleArray? = null
        private set
    var nulls: BooleanArray? = null
        private set
    var hasValue = false
        private set
    var failed = false
        private set

    fun read() = inBlocks(0, part.rows, 512) { from, to -> if (!failed) rows(from, to) }

    private fun rows(from: Int, to: Int) {
        val text = fields.text
        val starts = part.starts[fields.column]
        val ends = part.ends[fields.column]
        val first = part.first
        var ints = ints
        var longs = longs
        var doubles = doubles
        for (r in from until to) {
            var start = starts[first + r]
            var end = ends[first + r]
            var source = text
            if (start < -1) {
                source = fields.quoted[-2 - start].toCharArray()
                start = 0
                end = source.size
            }
            // trimmed as String.trim { it <= ' ' }
            if (start >= 0) {
                while (start < end && source[start] <= ' ') start++
                while (end > start && source[end - 1] <= ' ') end--
            }
            if (start < 0 || start == end) {
                (nulls ?: BooleanArray(part.rows).also { nulls = it })[r] = true
                continue
            }
            hasValue = true
            if (ints != null) {
                val v = parseInt(source, start, end)
                if (v != NOT_AN_INT) {
                    ints[r] = v.toInt()
                    continue
                }
                val long = parseLong(source, start, end)
                if (isLong(long, source, start, end)) {
                    val l = LongArray(part.rows)
                    for (q in 0 until r) l[q] = ints[q].toLong()
                    l[r] = long
                    longs = l
                    this.longs = l
                    ints = null
                    this.ints = null
                    continue
                }
                val d = DoubleArray(part.rows)
                for (q in 0 until r) d[q] = ints[q].toDouble()
                doubles = d
                this.doubles = d
                ints = null
                this.ints = null
            } else if (longs != null) {
                val long = parseLong(source, start, end)
                if (isLong(long, source, start, end)) {
                    longs[r] = long
                    continue
                }
                val d = DoubleArray(part.rows)
                for (q in 0 until r) d[q] = longs[q].toDouble()
                doubles = d
                this.doubles = d
                longs = null
                this.longs = null
            }
            val d = parseDouble(source, start, end)
            if (d.isNaN() && !source.concatToString(start, end).contains("NaN")) {
                failed = true
                return
            }
            doubles!![r] = d
        }
    }
}

/**
 * The code of each field of the column (-1 for null) and the distinct values, coded in the order they first appear: in
 * chunks of the rows, in parallel on the JVM, each with a dictionary of its own, then their codes made those of the
 * values of all.
 */
@OptIn(InternalMolapApi::class)
private fun codesOf(fields: FieldColumn): Pair<IntArray, List<String>> {
    val codes = IntArray(fields.size)
    val parts = fields.parts.indices.toList()
    val dictionaries = parts.mapInParallel { k ->
        val part = fields.parts[k]
        val starts = part.starts[fields.column]
        val ends = part.ends[fields.column]
        val offset = fields.offsets[k]
        val dictionary = RangeDictionary(fields.text)
        inBlocks(0, part.rows, 512) { from, to ->
            for (r in from until to) {
                val start = starts[part.first + r]
                codes[offset + r] = when {
                    start >= 0 -> dictionary.code(start, ends[part.first + r])
                    start == -1 -> -1
                    else -> dictionary.code(fields.quoted[-2 - start])
                }
            }
        }
        dictionary
    }
    val joined = joinTexts(dictionaries)!!
    if (dictionaries.size > 1) parts.mapInParallel { k ->
        val map = joined.codes[k]
        inBlocks(fields.offsets[k], fields.offsets[k + 1], 1024) { from, to -> for (r in from until to) { val c = codes[r]; if (c >= 0) codes[r] = map[c] } }
    }
    return codes to joined.texts
}

/**
 * The distinct strings of ranges of a [text] and of quoted fields, coded in the order they first appear: hashed and
 * compared in the texts, where each is kept as the range it was first seen in.
 */
@OptIn(InternalMolapApi::class)
private class RangeDictionary(private val text: CharArray) : DistinctTexts() {
    // the array of each quoted value, whose range is all of it; null for a range of the text
    private var others = arrayOfNulls<CharArray>(16)
    private var starts = IntArray(16)
    private var ends = IntArray(16)

    fun code(start: Int, end: Int): Int = code(text, start, end)

    fun code(value: String): Int = code(value.toCharArray(), 0, value.length)

    private fun code(text: CharArray, start: Int, end: Int): Int {
        var hash = 0
        for (k in start until end) hash = 31 * hash + text[k].code
        return code(hash, { isSame(it, text, start, end) }) {
            if (it == starts.size) {
                others = others.copyOf(it * 2)
                starts = starts.copyOf(it * 2)
                ends = ends.copyOf(it * 2)
            }
            if (text !== this.text) others[it] = text
            starts[it] = start
            ends[it] = end
        }
    }

    private fun isSame(code: Int, other: CharArray, start: Int, end: Int): Boolean {
        val own = others[code] ?: text
        val at = starts[code]
        if (ends[code] - at != end - start) return false
        for (k in 0 until end - start) if (own[at + k] != other[start + k]) return false
        return true
    }

    override fun isSame(code: Int, other: DistinctTexts, otherCode: Int): Boolean =
        (other as RangeDictionary).let { isSame(code, it.others[otherCode] ?: it.text, it.starts[otherCode], it.ends[otherCode]) }

    override fun text(code: Int): String = (others[code] ?: text).concatToString(starts[code], ends[code])
}
