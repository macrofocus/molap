/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.compression.Brotli
import org.molap.compression.Gzip
import org.molap.compression.Lz4
import org.molap.compression.Snappy
import org.molap.compression.Zstd
import org.molap.dataframe.DistinctTexts
import org.molap.dataframe.InternalMolapApi
import org.molap.dataframe.inBlocks
import org.molap.dataframe.joinTexts
import org.molap.io.LittleEndian
import org.molap.io.RandomAccessSource

/**
 * How the values of a column are held once decoded.
 *
 * @author Luc Girardin
 */
enum class ValueKind { BOOLEAN, INT, LONG, FLOAT, DOUBLE, STRING, BINARY }

/**
 * A column of a Parquet file as a table column: a field at the top of the schema, a primitive or a list of
 * primitives. Other groups (structs, maps) are not columns of the table.
 *
 * @author Luc Girardin
 */
class ParquetColumn(
    val name: String,
    /** The position of its leaf among the leaves of the schema, i.e. of its chunk in each row group. */
    val leafIndex: Int,
    /** The leaf: the primitive values (the elements of a list). */
    val leaf: SchemaElement,
    /** The field at the top of the schema: [leaf] itself, or the group of a list. */
    val field: SchemaElement,
    val maxDefinition: Int,
    val maxRepetition: Int,
    /** For a list: the definition level from which the list is not null (below: the row is null). */
    val listDefinition: Int,
) {
    /** Whether a row holds a list of values. */
    val isList: Boolean get() = maxRepetition > 0

    /** How the values are stored, one of [PhysicalType]. */
    val physicalType: Int get() = leaf.type ?: PhysicalType.BYTE_ARRAY

    /** What the values mean, null if the file does not say so in this form. */
    val logicalType: LogicalType? get() = leaf.logicalType

    /** How the values are held once read. */
    val kind: ValueKind = when (physicalType) {
        PhysicalType.BOOLEAN -> ValueKind.BOOLEAN
        PhysicalType.INT32 -> ValueKind.INT
        PhysicalType.INT64, PhysicalType.INT96 -> ValueKind.LONG
        PhysicalType.FLOAT -> ValueKind.FLOAT
        PhysicalType.DOUBLE -> ValueKind.DOUBLE
        PhysicalType.BYTE_ARRAY -> if (isText(leaf)) ValueKind.STRING else ValueKind.BINARY
        else -> ValueKind.BINARY
    }

    override fun toString(): String = "$name ($kind${if (isList) " list" else ""})"

    companion object {
        /** Whether the element [e] of the schema holds texts. */
        fun isText(e: SchemaElement): Boolean = when (e.logicalType) {
            LogicalType.StringType, LogicalType.EnumType, LogicalType.JsonType -> true
            null -> e.convertedType == ConvertedType.UTF8 || e.convertedType == ConvertedType.ENUM || e.convertedType == ConvertedType.JSON
            else -> false
        }
    }
}

/**
 * The decoded values of a column, over all the row groups. For a plain column, the values are indexed by row; for a
 * list, by element, with the elements of row r from [offsets][r] to [offsets][r + 1].
 *
 * @author Luc Girardin
 */
class ColumnValues(
    val kind: ValueKind,
    val rowCount: Int,
    /** Which rows have a value (null when all have one). */
    val present: BooleanArray?,
    val booleans: BooleanArray? = null,
    val ints: IntArray? = null,
    val longs: LongArray? = null,
    val floats: FloatArray? = null,
    val doubles: DoubleArray? = null,
    /** Strings ([ValueKind.STRING]) or byte arrays ([ValueKind.BINARY]); null for strings given by [codes]. */
    val objects: Array<Any?>? = null,
    val offsets: IntArray? = null,
    /** For a list, which elements have a value (null when all have one). */
    val elementPresent: BooleanArray? = null,
    /**
     * For strings, the codes of the values in [dictionary] (-1 for a null) when they come from one, beside [objects]:
     * the writer then builds its dictionary, statistics and bytes from the distinct strings, each encoded once.
     */
    val codes: IntArray? = null,
    val dictionary: List<Any?>? = null,
) {
    /** Whether the value at the [index] is there, not null. */
    fun isPresent(index: Int): Boolean = present == null || present[index]

    /** Whether more than half of the strings are known to be distinct: no dictionary is worth it. */
    internal var isMostlyDistinct = false

    /** The string or byte array at the [index], of the [objects] or of the [dictionary]. */
    internal fun objectAt(index: Int): Any? {
        val objects = objects
        if (objects != null) return objects[index]
        val code = codes!![index]
        return if (code < 0) null else dictionary!![code]
    }
}

/**
 * A Parquet file read from a [RandomAccessSource]: [open] reads only its footer (the schema, the row groups and the
 * key-value metadata); [read] reads a column, only the bytes of its chunks. Reads the files of other writers as well:
 * data pages v1 and v2; PLAIN, dictionary, RLE, DELTA_BINARY_PACKED, DELTA_(LENGTH_)BYTE_ARRAY and BYTE_STREAM_SPLIT
 * encodings; uncompressed, Snappy, gzip, zstd, Brotli, LZ4 and LZ4_RAW pages.
 *
 * @author Luc Girardin
 */
class ParquetFile private constructor(val source: RandomAccessSource, val metadata: FileMetaData) : AutoCloseable {
    /** The columns, the leaves of the schema. */
    val columns: List<ParquetColumn> = columnsOf(metadata.schema)

    /** The number of rows. */
    val rowCount: Long get() = metadata.numRows

    /** The column [name], null if there is none. */
    fun column(name: String): ParquetColumn? = columns.firstOrNull { it.name == name }

    /** The value of the footer key [key]. */
    fun metadata(key: String): String? = metadata.metadata(key)

    /** The byte ranges (offset to length) of the chunks of [column], one per row group (of [groups], if given). */
    fun chunkRanges(column: ParquetColumn, groups: List<Int>? = null): List<Pair<Long, Int>> =
        (groups ?: metadata.rowGroups.indices.toList()).map { g ->
            val meta = metadata.rowGroups[g].columns[column.leafIndex].metaData ?: throw IllegalArgumentException("No metadata for ${column.name}")
            meta.startOffset to meta.totalCompressedSize.toInt()
        }

    /** The number of rows of the row [groups] (all by default). */
    fun rowCount(groups: List<Int>?): Long = groups?.sumOf { metadata.rowGroups[it].numRows } ?: rowCount

    /**
     * Reads the values of [column], from its chunks in [source] (or from [chunks], already read): of all the row groups,
     * or only of [groups] (in their order), skipping the others.
     */
    suspend fun read(column: ParquetColumn, chunks: List<ByteArray>? = null, groups: List<Int>? = null): ColumnValues {
        if (chunks != null) return decode(column, chunks, groups)
        val rows = rowCount(groups)
        require(rows <= Int.MAX_VALUE) { "Too many rows: $rows" }
        val builder = ColumnBuilder(column, rows.toInt())
        val selected = groups ?: metadata.rowGroups.indices.toList()
        val ranges = chunkRanges(column, groups)
        for ((k, g) in selected.withIndex()) {
            val group = metadata.rowGroups[g]
            val meta = group.columns[column.leafIndex].metaData!!
            val bytes = chunks?.get(k) ?: source.read(ranges[k].first, ranges[k].second)
            builder.readChunk(bytes, meta, group.numRows)
        }
        return builder.build()
    }

    /** The values of [column] in the row groups [groups] (all by default) from its [chunks], read already. */
    fun decode(column: ParquetColumn, chunks: List<ByteArray>, groups: List<Int>? = null): ColumnValues = decode(column, chunks, groups, coded = false)

    /**
     * As [decode]; if [coded], the strings of a column whose pages are PLAIN or refer to dictionaries given as
     * [ColumnValues.codes] in one [ColumnValues.dictionary] rather than as [ColumnValues.objects], unless more than half
     * of them are distinct: the values of the dictionary are then those of the rows, in the order they first appear.
     */
    internal fun decode(column: ParquetColumn, chunks: List<ByteArray>, groups: List<Int>?, coded: Boolean): ColumnValues {
        val rows = rowCount(groups)
        require(rows <= Int.MAX_VALUE) { "Too many rows: $rows" }
        val builder = ColumnBuilder(column, rows.toInt(), coded)
        val selected = groups ?: metadata.rowGroups.indices.toList()
        for ((k, g) in selected.withIndex()) {
            val group = metadata.rowGroups[g]
            builder.readChunk(chunks[k], group.columns[column.leafIndex].metaData!!, group.numRows)
        }
        return builder.build()
    }

    /**
     * The minimum and maximum of [column] in the row group [group], from its statistics: numbers as doubles (timestamps
     * and dates as epoch milliseconds), texts as strings; null without statistics (or for other types).
     */
    fun bounds(column: ParquetColumn, group: Int): Pair<Comparable<*>, Comparable<*>>? {
        val statistics = metadata.rowGroups[group].columns[column.leafIndex].metaData?.statistics ?: return null
        val min = decode(column, statistics.minValue ?: statistics.min ?: return null) ?: return null
        val max = decode(column, statistics.maxValue ?: statistics.max ?: return null) ?: return null
        return min to max
    }

    /** A value of [column] as plain encoded in statistics. */
    private fun decode(column: ParquetColumn, bytes: ByteArray): Comparable<*>? {
        fun long(n: Int): Long {
            var v = 0L
            for (i in n - 1 downTo 0) v = (v shl 8) or (bytes[i].toLong() and 0xff)
            return v
        }
        return when (column.physicalType) {
            PhysicalType.INT32 -> if (bytes.size < 4) null else {
                val v = long(4).toInt().toDouble()
                // the legacy convertedType DATE of the older writers as the logical type DATE
                val date = column.logicalType == LogicalType.DateType || (column.logicalType == null && column.leaf.convertedType == ConvertedType.DATE)
                if (date) v * 86_400_000.0 else v
            }
            PhysicalType.INT64 -> if (bytes.size < 8) null else {
                val v = long(8).toDouble()
                // the legacy convertedType TIMESTAMP_MILLIS or TIMESTAMP_MICROS as the logical type TIMESTAMP
                val unit = (column.logicalType as? LogicalType.TimestampType)?.unit ?: if (column.logicalType != null) null else when (column.leaf.convertedType) {
                    ConvertedType.TIMESTAMP_MILLIS -> TimeUnit.MILLIS
                    ConvertedType.TIMESTAMP_MICROS -> TimeUnit.MICROS
                    else -> null
                }
                when (unit) {
                    TimeUnit.MICROS -> v / 1_000.0
                    TimeUnit.NANOS -> v / 1_000_000.0
                    else -> v
                }
            }
            PhysicalType.FLOAT -> if (bytes.size < 4) null else Float.fromBits(long(4).toInt()).toDouble()
            PhysicalType.DOUBLE -> if (bytes.size < 8) null else Double.fromBits(long(8))
            PhysicalType.BYTE_ARRAY -> bytes.decodeToString()
            else -> null
        }
    }

    /**
     * The row groups that may hold values of [column] between [min] and [max] (inclusive; null for no bound): those whose
     * bounds overlap the range, and those without statistics. For a time range, [min] and [max] are epoch milliseconds.
     */
    fun rowGroupsOverlapping(column: String, min: Comparable<*>?, max: Comparable<*>?): List<Int> {
        val c = column(column) ?: return metadata.rowGroups.indices.toList()
        return metadata.rowGroups.indices.filter { g ->
            val (low, high) = bounds(c, g) ?: return@filter true
            (min == null || compare(high, min) >= 0) && (max == null || compare(low, max) <= 0)
        }
    }

    /** The row groups that may hold one of [values] of [column] (the ids of the series wanted). */
    fun rowGroupsContaining(column: String, values: Collection<Comparable<*>>): List<Int> {
        val c = column(column) ?: return metadata.rowGroups.indices.toList()
        return metadata.rowGroups.indices.filter { g ->
            val (low, high) = bounds(c, g) ?: return@filter true
            values.any { compare(it, low) >= 0 && compare(it, high) <= 0 }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun compare(a: Comparable<*>, b: Comparable<*>): Int = when {
        // 0.0 and -0.0 the same
        a is Number && b is Number -> (a.toDouble() + 0.0).compareTo(b.toDouble() + 0.0)
        a is String && b is String -> a.compareTo(b)
        else -> (a as Comparable<Any>).compareTo(b)
    }

    /** The offset index of [chunk] (where its data pages are, and their first rows), if the file has a page index. */
    suspend fun offsetIndex(chunk: ColumnChunk): OffsetIndex? {
        val at = chunk.offsetIndexOffset ?: return null
        return ParquetThrift.readOffsetIndex(source.read(at, chunk.offsetIndexLength ?: return null))
    }

    /** The column index of [chunk] (the bounds and nulls of each data page), if the file has one for it. */
    suspend fun columnIndex(chunk: ColumnChunk): ColumnIndex? {
        val at = chunk.columnIndexOffset ?: return null
        return ParquetThrift.readColumnIndex(source.read(at, chunk.columnIndexLength ?: return null))
    }

    override fun close() = source.close()

    companion object {
        /** The bytes that a Parquet file starts and ends with. */
        val MAGIC = "PAR1".encodeToByteArray()

        /** Whether [bytes] start as a Parquet file. */
        fun isParquet(bytes: ByteArray): Boolean = bytes.size >= 4 && (0 until 4).all { bytes[it] == MAGIC[it] }

        /** Reads the footer of the Parquet file in [source], with its last 64 KB first (the footer usually fits). */
        suspend fun open(source: RandomAccessSource): ParquetFile {
            val size = source.size
            require(size >= 12) { "Not a Parquet file" }
            val tailLength = minOf(size, 64L shl 10).toInt()
            val tail = source.read(size - tailLength, tailLength)
            require((0 until 4).all { tail[tail.size - 4 + it] == MAGIC[it] }) { "Not a Parquet file (no PAR1 at its end)" }
            val footerLength = LittleEndian.int(tail, tail.size - 8)
            require(footerLength > 0 && footerLength <= size - 12) { "Damaged Parquet footer" }
            val metadata = if (footerLength + 8 <= tail.size) {
                ParquetThrift.readFileMetaData(tail, tail.size - 8 - footerLength, tail.size - 8)
            } else {
                ParquetThrift.readFileMetaData(source.read(size - 8 - footerLength, footerLength))
            }
            return ParquetFile(source, metadata)
        }

        /** The columns of a schema: the primitives and lists of primitives at its top; the leaves of the others counted. */
        internal fun columnsOf(schema: List<SchemaElement>): List<ParquetColumn> {
            val columns = ArrayList<ParquetColumn>()
            var index = 1
            var leaf = 0
            val fields = schema.firstOrNull()?.numChildren ?: 0
            repeat(fields) {
                val field = schema[index]
                val optional = field.repetition == Repetition.OPTIONAL
                val repeated = field.repetition == Repetition.REPEATED
                if (field.numChildren == null || field.numChildren == 0) {
                    // A primitive, or a repeated primitive (a list of the oldest writers)
                    columns += if (repeated) {
                        ParquetColumn(field.name, leaf, field, field, 1, 1, 0)
                    } else {
                        ParquetColumn(field.name, leaf, field, field, if (optional) 1 else 0, 0, 0)
                    }
                    leaf++
                    index++
                } else {
                    val isList = field.logicalType == LogicalType.ListType || field.convertedType == ConvertedType.LIST
                    val listColumn = if (isList && field.numChildren == 1) listColumn(schema, index, leaf) else null
                    if (listColumn != null) columns += listColumn
                    val end = skip(schema, index)
                    leaf += (index until end).count { schema[it].numChildren == null || schema[it].numChildren == 0 }
                    index = end
                }
            }
            return columns
        }

        /** The list at [index] if its elements are primitives, in the standard 3 levels or the older 2 levels. */
        private fun listColumn(schema: List<SchemaElement>, index: Int, leaf: Int): ParquetColumn? {
            val field = schema[index]
            val listDefinition = if (field.repetition == Repetition.OPTIONAL) 1 else 0
            val repeated = schema.getOrNull(index + 1) ?: return null
            if (repeated.repetition != Repetition.REPEATED) return null
            return if (repeated.numChildren == null || repeated.numChildren == 0) {
                // 2 levels: repeated <primitive> element
                ParquetColumn(field.name, leaf, repeated, field, listDefinition + 1, 1, listDefinition)
            } else if (repeated.numChildren == 1) {
                val element = schema.getOrNull(index + 2) ?: return null
                if (element.numChildren != null && element.numChildren != 0) return null
                val definition = listDefinition + 1 + (if (element.repetition == Repetition.OPTIONAL) 1 else 0)
                ParquetColumn(field.name, leaf, element, field, definition, 1, listDefinition)
            } else {
                null
            }
        }

        /** The index after the element at [index] and all its descendants. */
        private fun skip(schema: List<SchemaElement>, index: Int): Int {
            var i = index + 1
            repeat(schema[index].numChildren ?: 0) { i = skip(schema, i) }
            return i
        }
    }
}

/** Decompresses a page. */
internal fun decompress(codec: Int, bytes: ByteArray, offset: Int, length: Int, size: Int): ByteArray = when (codec) {
    Codec.UNCOMPRESSED -> if (offset == 0 && length == bytes.size) bytes else bytes.copyOfRange(offset, offset + length)
    Codec.GZIP -> Gzip.decompress(bytes, offset, length, size)
    Codec.SNAPPY -> Snappy.decompress(bytes, offset, length)
    Codec.ZSTD -> Zstd.decompress(bytes, offset, length, size)
    Codec.BROTLI -> Brotli.decompress(bytes, offset, length, size)
    Codec.LZ4_RAW -> Lz4.decompressBlock(bytes, offset, length, size)
    // The deprecated LZ4: Hadoop's framing (parquet-java), an LZ4 frame or a raw block, depending on the writer
    Codec.LZ4 -> Lz4.decompress(bytes, offset, length, size)
    else -> throw UnsupportedOperationException("Parquet pages compressed with codec $codec cannot be read")
}

/** Accumulates the values of the pages of a column, row group after row group. */
private class ColumnBuilder(
    private val column: ParquetColumn,
    private val rowCount: Int,
    /** Whether the strings may be given as codes in a dictionary. */
    private val coded: Boolean = false,
) {
    private val kind = column.kind
    private val maxDefinition = column.maxDefinition
    private val maxRepetition = column.maxRepetition

    /** The number of rows, or of list elements, read so far. */
    private var size = 0
    private var rows = 0
    private var capacity = if (column.isList) maxOf(16, rowCount) else rowCount

    private var present: BooleanArray? = null
    private var elementPresent: BooleanArray? = null
    private var offsets: IntArray? = if (column.isList) IntArray(rowCount + 1) else null

    private var booleans: BooleanArray? = if (kind == ValueKind.BOOLEAN) BooleanArray(capacity) else null
    private var ints: IntArray? = if (kind == ValueKind.INT) IntArray(capacity) else null
    private var longs: LongArray? = if (kind == ValueKind.LONG) LongArray(capacity) else null
    private var floats: FloatArray? = if (kind == ValueKind.FLOAT) FloatArray(capacity) else null
    private var doubles: DoubleArray? = if (kind == ValueKind.DOUBLE) DoubleArray(capacity) else null
    private var objects: Array<Any?>? = if (kind == ValueKind.BINARY || (kind == ValueKind.STRING && !coded)) arrayOfNulls(capacity) else null

    /** The codes of the strings, instead of [objects]: in the dictionary of their chunk or page, then in that of all. */
    private var codes: IntArray? = null

    private var mostlyDistinct = false

    /** The dictionary page of the current chunk. */
    private var dictionary: Dictionary? = null

    /** A dictionary page, decompressed and decoded when first used: those of the chunks in parallel in [build]. */
    private class Dictionary(val column: ParquetColumn, val size: Int, decompress: () -> ByteArray) {
        val page: ByteArray by lazy(decompress)
        val values: PageValues by lazy { PageValues.plain(column, page, 0, page.size, size) }
    }

    /**
     * For a column of single values, its data pages, at their rows, decoded in [build] in parallel (on the JVM): each
     * page holds as many rows as values, so that its first row is known from the headers of the pages before it.
     */
    private val pages = ArrayList<Page>()

    private companion object {
        /** The values of a slice of a large dictionary page decoded apart. */
        const val SLICE = 1 shl 16
    }

    private class Page(val bytes: ByteArray, val header: PageHeader, val start: Int, val codec: Int, val dictionary: Dictionary?, val at: Int) {
        val encoding: Int? get() = header.dataPageHeader?.encoding ?: header.dataPageHeaderV2?.encoding

        /** Whether its values are indices in its dictionary. */
        val isCoded: Boolean get() = encoding.let { it == Encoding.RLE_DICTIONARY || it == Encoding.PLAIN_DICTIONARY }

        /** The distinct strings of a PLAIN page whose strings are coded. */
        var texts: PageTexts? = null
    }

    fun build(): ColumnValues {
        if (kind == ValueKind.STRING && objects == null) {
            if (pages.isNotEmpty() && pages.all { it.isCoded || it.encoding == Encoding.PLAIN }) codes = IntArray(rowCount) else objects = arrayOfNulls(capacity)
        }
        var strings: List<Any?>? = null
        if (pages.isNotEmpty()) {
            if (codes == null) parallelMap(pages.mapNotNull { it.dictionary }.distinct()) { it.values }
            // The definition levels of the pages with nulls, the others with a value at every row
            val levels = parallelMap(pages) { decode(it) }
            if (levels.any { it != null }) {
                val present = present ?: BooleanArray(rowCount) { it < pages.first().at }.also { present = it }
                for ((k, page) in pages.withIndex()) {
                    val count = (if (k + 1 < pages.size) pages[k + 1].at else size) - page.at
                    val definition = levels[k]
                    if (definition == null) present.fill(true, page.at, page.at + count)
                    else for (i in 0 until count) present[page.at + i] = definition[i] == maxDefinition
                }
            } else {
                present?.fill(true, pages.first().at, size)
            }
            if (codes != null) strings = joinDictionaries()
            pages.clear()
        }
        return ColumnValues(kind, rowCount, present, booleans, ints, longs, floats, doubles, objects, offsets, elementPresent, codes, strings).also { it.isMostlyDistinct = mostlyDistinct }
    }

    /**
     * Makes the [codes] in the dictionaries of the chunks and pages those in a dictionary of all, given: of the strings of
     * the rows only, in the order they first appear, as a [org.molap.dataframe.DataColumnBuilder] has them. Null if more
     * than half are distinct: the strings are then placed in [objects].
     */
    @OptIn(InternalMolapApi::class)
    private fun joinDictionaries(): List<String>? {
        val codes = codes!!
        codes.fill(-1, size, rowCount)
        fun end(k: Int) = if (k + 1 < pages.size) pages[k + 1].at else size
        // The pages with the same dictionary together, those without one each on its own
        val parts = ArrayList<IntRange>()
        for (k in pages.indices) {
            val last = parts.lastOrNull()
            if (last != null && pages[k].isCoded && pages[last.first].isCoded && pages[last.first].dictionary === pages[k].dictionary) parts[parts.lastIndex] = last.first..k
            else parts.add(k..k)
        }
        // For each, its distinct strings, and the codes in them of those of its dictionary
        val maps = arrayOfNulls<IntArray>(parts.size)
        val texts = parallelMap(parts.indices.toList()) { k ->
            val first = pages[parts[k].first]
            first.texts ?: dictionaryOf(first).let { dictionary ->
                PageTexts(dictionary.page).also { maps[k] = codesIn(it, dictionary, codes, first.at, end(parts[k].last)) }
            }
        }
        val joined = joinTexts(texts, rowCount / 2 + 1)
        val objects = if (joined == null) arrayOfNulls<Any?>(capacity) else null
        // A string not in UTF-8 may read as another one: its rows given the code of the first
        var strings = joined?.texts
        var same: IntArray? = null
        if (strings != null && strings.any { '\uFFFD' in it }) {
            val first = LinkedHashMap<String, Int>()
            same = IntArray(strings.size) { first.getOrPut(strings!![it]) { first.size } }
            strings = first.keys.toList()
        }
        parallelMap(parts.indices.toList()) { k ->
            val map = maps[k]
            if (objects != null) {
                val values = Array(texts[k].size) { texts[k].text(it) }
                inBlocks(pages[parts[k].first].at, end(parts[k].last)) { a, b ->
                    for (r in a until b) { val c = codes[r]; if (c >= 0) objects[r] = values[if (map != null) map[c] else c] }
                }
            } else {
                val own = joined!!.codes[k]
                if (same != null) for (i in own.indices) own[i] = same[own[i]]
                val to = if (map == null) own else IntArray(map.size) { if (map[it] < 0) -1 else own[map[it]] }
                inBlocks(pages[parts[k].first].at, end(parts[k].last)) { a, b -> for (r in a until b) { val c = codes[r]; if (c >= 0) codes[r] = to[c] } }
            }
        }
        if (joined != null) return strings
        this.objects = objects
        this.codes = null
        mostlyDistinct = true
        return null
    }

    /** The codes in [texts] of the strings of a [dictionary] that the [codes] of the rows [from, to) use, added in their order; -1 for the others. */
    private fun codesIn(texts: PageTexts, dictionary: Dictionary, codes: IntArray, from: Int, to: Int): IntArray {
        val page = dictionary.page
        val starts = IntArray(dictionary.size + 1)
        for (i in 0 until dictionary.size) starts[i + 1] = PageTexts.next(page, starts[i], page.size)
        val map = IntArray(dictionary.size) { -1 }
        var remaining = map.size
        var r = from
        while (r < to && remaining > 0) {
            val c = codes[r++]
            if (c >= 0 && map[c] < 0) {
                map[c] = texts.code(starts[c] + 4, starts[c + 1])
                remaining--
            }
        }
        return map
    }

    /**
     * The distinct strings of a [page], as the bytes they first appear as in it.
     *
     * @author Luc Girardin
     */
    @OptIn(InternalMolapApi::class)
    private class PageTexts(private val page: ByteArray) : DistinctTexts() {
        private var starts = IntArray(16)
        private var ends = IntArray(16)

        /** The code of the string at page[start, end). */
        fun code(start: Int, end: Int): Int {
            var hash = 0
            for (i in start until end) hash = 31 * hash + page[i]
            return code(hash, { isSame(it, page, start, end) }) {
                if (it == starts.size) {
                    starts = starts.copyOf(it * 2)
                    ends = ends.copyOf(it * 2)
                }
                starts[it] = start
                ends[it] = end
            }
        }

        private fun isSame(code: Int, other: ByteArray, start: Int, end: Int): Boolean {
            val own = starts[code]
            if (ends[code] - own != end - start) return false
            for (i in 0 until end - start) if (page[own + i] != other[start + i]) return false
            return true
        }

        override fun isSame(code: Int, other: DistinctTexts, otherCode: Int): Boolean =
            (other as PageTexts).let { isSame(code, it.page, it.starts[otherCode], it.ends[otherCode]) }

        override fun text(code: Int): String = page.decodeToString(starts[code], ends[code])

        companion object {
            /** Where the PLAIN encoded string at [position] of [page] ends, before [end]. */
            fun next(page: ByteArray, position: Int, end: Int): Int {
                require(position + 4 <= end) { "Truncated BYTE_ARRAY values" }
                val length = LittleEndian.int(page, position)
                require(length >= 0 && length <= end - position - 4) { "Truncated BYTE_ARRAY values" }
                return position + 4 + length
            }
        }
    }

    private fun dictionaryOf(page: Page): Dictionary =
        page.dictionary ?: throw IllegalArgumentException("Dictionary encoded page without a dictionary in ${column.name}")

    /** Decodes [count] indices in a dictionary of [size] values into the [codes] from [at]. */
    private fun decodeCodes(page: ByteArray, position: Int, end: Int, bitWidth: Int, count: Int, size: Int, codes: IntArray, at: Int) {
        Hybrid.decode(page, position, end, bitWidth, count, codes, at)
        var outside = false
        for (r in at until at + count) if (codes[r] < 0 || codes[r] >= size) outside = true
        require(!outside) { "Dictionary index out of 0..$size in ${column.name}" }
    }

    /** Decompresses and decodes [page] into its rows; its definition levels if it has rows without a value. */
    private fun decode(page: Page): IntArray? {
        val header = page.header
        val h1 = header.dataPageHeader
        val count: Int
        val encoding: Int
        val data: ByteArray
        var p = 0
        var definition: IntArray? = null
        if (h1 != null) {
            count = h1.numValues
            encoding = h1.encoding
            data = decompress(page.codec, page.bytes, page.start, header.compressedPageSize, header.uncompressedPageSize)
            if (maxDefinition > 0) {
                require(h1.definitionLevelEncoding == Encoding.RLE) { "Definition levels encoded with ${h1.definitionLevelEncoding} cannot be read" }
                val length = LittleEndian.int(data, p)
                definition = IntArray(count).also { Hybrid.decode(data, p + 4, p + 4 + length, bitWidth(maxDefinition), count, it) }
                p += 4 + length
            }
        } else {
            val h = header.dataPageHeaderV2!!
            count = h.numValues
            encoding = h.encoding
            var q = page.start + h.repetitionLevelsByteLength
            if (maxDefinition > 0) {
                definition = IntArray(count).also { Hybrid.decode(page.bytes, q, q + h.definitionLevelsByteLength, bitWidth(maxDefinition), count, it) }
            }
            q += h.definitionLevelsByteLength
            val levels = h.repetitionLevelsByteLength + h.definitionLevelsByteLength
            val compressed = header.compressedPageSize - levels
            data = if (h.isCompressed) decompress(page.codec, page.bytes, q, compressed, header.uncompressedPageSize - levels) else page.bytes.copyOfRange(q, q + compressed)
        }
        var nonNull = count
        if (definition != null) {
            nonNull = 0
            for (d in definition) if (d == maxDefinition) nonNull++
        }
        if (nonNull == count && decodeInto(encoding, data, p, data.size, count, page.dictionary, page.at)) return null
        val codes = codes
        if (codes != null && encoding == Encoding.PLAIN) {
            val texts = PageTexts(data)
            val levels = definition
            inBlocks(0, count) { a, b ->
                for (i in a until b) codes[page.at + i] = if (levels != null && levels[i] != maxDefinition) -1 else {
                    val next = PageTexts.next(data, p, data.size)
                    texts.code(p + 4, next).also { p = next }
                }
            }
            page.texts = texts
            return if (nonNull == count) null else definition
        }
        if (codes != null) {
            val indices = IntArray(nonNull)
            if (nonNull > 0) decodeCodes(data, p + 1, data.size, data[p].toInt() and 0xff, nonNull, dictionaryOf(page).size, indices, 0)
            val levels = definition!!
            var v = 0
            for (i in 0 until count) codes[page.at + i] = if (levels[i] == maxDefinition) indices[v++] else -1
            return levels
        }
        val values = pageValues(nonNull, encoding, data, p, data.size, page.dictionary?.values)
        if (nonNull == count) {
            values.copyTo(this, 0, page.at, count)
            return null
        }
        // The runs of rows with a value copied at once
        var v = 0
        var i = 0
        val levels = definition!!
        while (i < count) {
            if (levels[i] != maxDefinition) {
                i++
                continue
            }
            val start = i
            while (i < count && levels[i] == maxDefinition) i++
            values.copyTo(this, v, page.at + start, i - start)
            v += i - start
        }
        return levels
    }

    /**
     * Decodes the [count] values of a page without nulls straight into the rows from [at], when they are numbers PLAIN
     * encoded or the indices of a dictionary; whether it did.
     */
    private fun decodeInto(encoding: Int, page: ByteArray, position: Int, end: Int, count: Int, dictionary: Dictionary?, at: Int): Boolean {
        when (encoding) {
            Encoding.PLAIN -> when (column.physicalType) {
                PhysicalType.INT32 -> Plain.ints(page, position, count, ints ?: return false, at)
                PhysicalType.INT64 -> Plain.longs(page, position, count, longs ?: return false, at)
                PhysicalType.FLOAT -> Plain.floats(page, position, count, floats ?: return false, at)
                PhysicalType.DOUBLE -> Plain.doubles(page, position, count, doubles ?: return false, at)
                else -> return false
            }
            Encoding.PLAIN_DICTIONARY, Encoding.RLE_DICTIONARY -> {
                val d = dictionary ?: throw IllegalArgumentException("Dictionary encoded page without a dictionary in ${column.name}")
                if (count == 0) return true
                val bitWidth = page[position].toInt() and 0xff
                val codes = codes
                val indices = if (codes != null) codes else IntArray(count)
                // A large page in slices decoded in parallel (on the JVM), each from the start of one of its runs
                val slices = if (count >= SLICE * 2) Hybrid.slices(page, position + 1, end, bitWidth, count, count / SLICE) else listOf(intArrayOf(0, position + 1))
                parallelMap(slices.indices.toList()) { k ->
                    val from = slices[k][0]
                    val to = if (k + 1 < slices.size) slices[k + 1][0] else count
                    if (codes != null) decodeCodes(page, slices[k][1], end, bitWidth, to - from, d.size, codes, at + from)
                    else {
                        Hybrid.decode(page, slices[k][1], end, bitWidth, to - from, indices, from)
                        d.values.gather(indices, from, to, this, at)
                    }
                }
            }
            else -> return false
        }
        return true
    }

    fun readChunk(bytes: ByteArray, meta: ColumnMetaData, groupRows: Long) {
        dictionary = null
        var position = 0
        var values = 0L
        while (values < meta.numValues && position < bytes.size) {
            val reader = CompactReader(bytes, position)
            val header = ParquetThrift.readPageHeader(reader)
            val start = reader.position
            require(start + header.compressedPageSize <= bytes.size) { "Truncated Parquet column chunk of ${column.name}" }
            if (!column.isList && maxRepetition == 0 && (header.type == PageType.DATA_PAGE || header.type == PageType.DATA_PAGE_V2)) {
                // Decoded in build, in parallel
                val n = header.dataPageHeader?.numValues ?: header.dataPageHeaderV2?.numValues
                    ?: throw IllegalArgumentException("No data page header")
                require(size + n <= rowCount) { "More values than rows in ${column.name}" }
                pages.add(Page(bytes, header, start, meta.codec, dictionary, size))
                size += n
                rows = size
                values += n
                position = start + header.compressedPageSize
                continue
            }
            when (header.type) {
                PageType.DICTIONARY_PAGE -> {
                    val h = header.dictionaryPageHeader ?: throw IllegalArgumentException("No dictionary page header")
                    dictionary = Dictionary(column, h.numValues) { decompress(meta.codec, bytes, start, header.compressedPageSize, header.uncompressedPageSize) }
                }
                PageType.DATA_PAGE -> {
                    val h = header.dataPageHeader ?: throw IllegalArgumentException("No data page header")
                    val page = decompress(meta.codec, bytes, start, header.compressedPageSize, header.uncompressedPageSize)
                    var p = 0
                    val repetition = if (maxRepetition > 0) {
                        val length = LittleEndian.int(page, p)
                        IntArray(h.numValues).also { Hybrid.decode(page, p + 4, p + 4 + length, bitWidth(maxRepetition), h.numValues, it); p += 4 + length }
                    } else null
                    val definition = if (maxDefinition > 0) {
                        require(h.definitionLevelEncoding == Encoding.RLE) { "Definition levels encoded with ${h.definitionLevelEncoding} cannot be read" }
                        val length = LittleEndian.int(page, p)
                        IntArray(h.numValues).also { Hybrid.decode(page, p + 4, p + 4 + length, bitWidth(maxDefinition), h.numValues, it); p += 4 + length }
                    } else null
                    addPage(h.numValues, h.encoding, page, p, page.size, repetition, definition)
                    values += h.numValues
                }
                PageType.DATA_PAGE_V2 -> {
                    val h = header.dataPageHeaderV2 ?: throw IllegalArgumentException("No data page v2 header")
                    var p = start
                    val repetition = if (maxRepetition > 0) {
                        IntArray(h.numValues).also { Hybrid.decode(bytes, p, p + h.repetitionLevelsByteLength, bitWidth(maxRepetition), h.numValues, it) }
                    } else null
                    p += h.repetitionLevelsByteLength
                    val definition = if (maxDefinition > 0) {
                        IntArray(h.numValues).also { Hybrid.decode(bytes, p, p + h.definitionLevelsByteLength, bitWidth(maxDefinition), h.numValues, it) }
                    } else null
                    p += h.definitionLevelsByteLength
                    val levels = h.repetitionLevelsByteLength + h.definitionLevelsByteLength
                    val compressed = header.compressedPageSize - levels
                    val page = if (h.isCompressed) decompress(meta.codec, bytes, p, compressed, header.uncompressedPageSize - levels) else bytes.copyOfRange(p, p + compressed)
                    addPage(h.numValues, h.encoding, page, 0, page.size, repetition, definition)
                    values += h.numValues
                }
                else -> {}
            }
            position = start + header.compressedPageSize
        }
    }

    private fun addPage(count: Int, encoding: Int, page: ByteArray, position: Int, end: Int, repetition: IntArray?, definition: IntArray?) {
        val nonNull = if (definition == null) count else definition.count { it == maxDefinition }
        val values = pageValues(nonNull, encoding, page, position, end, dictionary?.values)
        if (column.isList) addListValues(count, values, repetition!!, definition!!) else addValues(count, values, definition)
    }

    /** The [nonNull] values of a page encoded with [encoding] at page[position, end). */
    private fun pageValues(nonNull: Int, encoding: Int, page: ByteArray, position: Int, end: Int, dictionary: PageValues?): PageValues =
        when (encoding) {
            Encoding.PLAIN -> PageValues.plain(column, page, position, end, nonNull)
            Encoding.PLAIN_DICTIONARY, Encoding.RLE_DICTIONARY -> {
                val dictionary = dictionary ?: throw IllegalArgumentException("Dictionary encoded page without a dictionary in ${column.name}")
                val indices = IntArray(nonNull)
                if (nonNull > 0) Hybrid.decode(page, position + 1, end, page[position].toInt() and 0xff, nonNull, indices)
                dictionary.select(indices)
            }
            Encoding.RLE -> {
                require(kind == ValueKind.BOOLEAN) { "RLE values of ${column.name}" }
                val length = LittleEndian.int(page, position)
                val bits = IntArray(nonNull)
                Hybrid.decode(page, position + 4, position + 4 + length, 1, nonNull, bits)
                PageValues(kind, nonNull, booleans = BooleanArray(nonNull) { bits[it] != 0 })
            }
            Encoding.DELTA_BINARY_PACKED -> {
                val longs = DeltaBinaryPacked.decode(ByteCursor(page, position, end), nonNull)
                when (kind) {
                    ValueKind.INT -> PageValues(kind, nonNull, ints = IntArray(nonNull) { longs[it].toInt() })
                    ValueKind.LONG -> PageValues(kind, nonNull, longs = longs)
                    else -> throw IllegalArgumentException("DELTA_BINARY_PACKED values of ${column.name}")
                }
            }
            Encoding.DELTA_LENGTH_BYTE_ARRAY -> {
                val cursor = ByteCursor(page, position, end)
                val lengths = DeltaBinaryPacked.decode(cursor, nonNull)
                var p = cursor.position
                PageValues.objects(column, nonNull) { i ->
                    val length = lengths[i].toInt()
                    require(p + length <= end) { "Truncated DELTA_LENGTH_BYTE_ARRAY data" }
                    page.copyOfRange(p, p + length).also { p += length }
                }
            }
            Encoding.DELTA_BYTE_ARRAY -> {
                val cursor = ByteCursor(page, position, end)
                val prefixes = DeltaBinaryPacked.decode(cursor, nonNull)
                val lengths = DeltaBinaryPacked.decode(cursor, nonNull)
                var p = cursor.position
                var previous = ByteArray(0)
                PageValues.objects(column, nonNull) { i ->
                    val prefix = prefixes[i].toInt()
                    val length = lengths[i].toInt()
                    require(prefix <= previous.size && p + length <= end) { "Damaged DELTA_BYTE_ARRAY data" }
                    val value = ByteArray(prefix + length)
                    previous.copyInto(value, 0, 0, prefix)
                    page.copyInto(value, prefix, p, p + length)
                    p += length
                    previous = value
                    value
                }
            }
            Encoding.BYTE_STREAM_SPLIT -> {
                val width = when (column.physicalType) {
                    PhysicalType.FLOAT, PhysicalType.INT32 -> 4
                    PhysicalType.DOUBLE, PhysicalType.INT64 -> 8
                    PhysicalType.FIXED_LEN_BYTE_ARRAY -> column.leaf.typeLength ?: 1
                    else -> throw IllegalArgumentException("BYTE_STREAM_SPLIT values of ${column.name}")
                }
                val plain = ByteStreamSplit.decode(page, position, end, nonNull, width)
                PageValues.plain(column, plain, 0, plain.size, nonNull)
            }
            else -> throw UnsupportedOperationException("Parquet values encoded with $encoding cannot be read (${column.name})")
        }

    /** Places the values of a page of a plain column in its rows, the rows without a value marked absent. */
    private fun addValues(count: Int, values: PageValues, definition: IntArray?) {
        require(size + count <= rowCount) { "More values than rows in ${column.name}" }
        if (definition == null) {
            values.copyTo(this, 0, size, count)
        } else {
            val present = present ?: BooleanArray(rowCount) { it < size }.also { present = it }
            // The runs of rows with a value copied at once (they were copied one by one)
            var v = 0
            var i = 0
            while (i < count) {
                if (definition[i] != maxDefinition) {
                    i++
                    continue
                }
                val start = i
                while (i < count && definition[i] == maxDefinition) i++
                val run = i - start
                values.copyTo(this, v, size + start, run)
                present.fill(true, size + start, size + i)
                v += run
            }
        }
        size += count
        rows = size
    }

    /** Places the elements of a page of a list column, a new row starting at each repetition level 0. */
    private fun addListValues(count: Int, values: PageValues, repetition: IntArray, definition: IntArray) {
        val offsets = offsets!!
        var v = 0
        for (i in 0 until count) {
            if (repetition[i] == 0) {
                require(rows < rowCount) { "More rows than declared in ${column.name}" }
                offsets[rows] = size
                rows++
                offsets[rows] = size
                if (definition[i] < column.listDefinition) {
                    // The list is null
                    val present = present ?: BooleanArray(rowCount) { it < rows - 1 }.also { present = it }
                    present[rows - 1] = false
                    continue
                }
                present?.set(rows - 1, true)
            }
            if (definition[i] <= column.listDefinition) continue
            // An element: with a value, or null
            ensureCapacity(size + 1)
            if (definition[i] == maxDefinition) {
                values.copyTo(this, v++, size, 1)
                elementPresent?.set(size, true)
            } else {
                val elementPresent = elementPresent ?: BooleanArray(capacity) { it < size }.also { elementPresent = it }
                elementPresent[size] = false
            }
            size++
            offsets[rows] = size
        }
    }

    private fun ensureCapacity(needed: Int) {
        if (needed <= capacity) return
        val newCapacity = maxOf(needed, capacity * 2)
        booleans = booleans?.copyOf(newCapacity)
        ints = ints?.copyOf(newCapacity)
        longs = longs?.copyOf(newCapacity)
        floats = floats?.copyOf(newCapacity)
        doubles = doubles?.copyOf(newCapacity)
        objects = objects?.copyOf(newCapacity)
        elementPresent = elementPresent?.copyOf(newCapacity)
        capacity = newCapacity
    }

    fun setBooleans(from: BooleanArray, src: Int, dst: Int, n: Int) = from.copyInto(booleans!!, dst, src, src + n)
    fun setInts(from: IntArray, src: Int, dst: Int, n: Int) = from.copyInto(ints!!, dst, src, src + n)
    fun setLongs(from: LongArray, src: Int, dst: Int, n: Int) = from.copyInto(longs!!, dst, src, src + n)
    fun setFloats(from: FloatArray, src: Int, dst: Int, n: Int) = from.copyInto(floats!!, dst, src, src + n)
    fun setDoubles(from: DoubleArray, src: Int, dst: Int, n: Int) = from.copyInto(doubles!!, dst, src, src + n)
    fun setObjects(from: Array<Any?>, src: Int, dst: Int, n: Int) = from.copyInto(objects!!, dst, src, src + n)

    /** The non-null values of a page (or of a dictionary), in order. */
    class PageValues(
        val kind: ValueKind,
        val size: Int,
        val booleans: BooleanArray? = null,
        val ints: IntArray? = null,
        val longs: LongArray? = null,
        val floats: FloatArray? = null,
        val doubles: DoubleArray? = null,
        val objects: Array<Any?>? = null,
    ) {
        fun copyTo(builder: ColumnBuilder, src: Int, dst: Int, n: Int) {
            when (kind) {
                ValueKind.BOOLEAN -> builder.setBooleans(booleans!!, src, dst, n)
                ValueKind.INT -> builder.setInts(ints!!, src, dst, n)
                ValueKind.LONG -> builder.setLongs(longs!!, src, dst, n)
                ValueKind.FLOAT -> builder.setFloats(floats!!, src, dst, n)
                ValueKind.DOUBLE -> builder.setDoubles(doubles!!, src, dst, n)
                ValueKind.STRING, ValueKind.BINARY -> builder.setObjects(objects!!, src, dst, n)
            }
        }

        /** The values of the dictionary at indices[start, end), placed in the rows of [builder] from at + start. */
        fun gather(indices: IntArray, start: Int, end: Int, builder: ColumnBuilder, at: Int) {
            // Each index checked as it is used (JavaScript reads outside an array without failing)
            fun bad(i: Int): Nothing = throw IllegalArgumentException("Dictionary index $i out of 0..$size")
            val n = size
            when (kind) {
                ValueKind.BOOLEAN -> { val from = booleans!!; val to = builder.booleans!!; for (k in start until end) { val i = indices[k]; if (i < 0 || i >= n) bad(i); to[at + k] = from[i] } }
                ValueKind.INT -> { val from = ints!!; val to = builder.ints!!; for (k in start until end) { val i = indices[k]; if (i < 0 || i >= n) bad(i); to[at + k] = from[i] } }
                ValueKind.LONG -> { val from = longs!!; val to = builder.longs!!; for (k in start until end) { val i = indices[k]; if (i < 0 || i >= n) bad(i); to[at + k] = from[i] } }
                ValueKind.FLOAT -> { val from = floats!!; val to = builder.floats!!; for (k in start until end) { val i = indices[k]; if (i < 0 || i >= n) bad(i); to[at + k] = from[i] } }
                ValueKind.DOUBLE -> { val from = doubles!!; val to = builder.doubles!!; for (k in start until end) { val i = indices[k]; if (i < 0 || i >= n) bad(i); to[at + k] = from[i] } }
                // The same String for the same entry: the rows share it
                ValueKind.STRING, ValueKind.BINARY -> { val from = objects!!; val to = builder.objects!!; for (k in start until end) { val i = indices[k]; if (i < 0 || i >= n) bad(i); to[at + k] = from[i] } }
            }
        }

        /** The values of the dictionary at [indices]. */
        fun select(indices: IntArray): PageValues {
            for (i in indices) require(i in 0 until size) { "Dictionary index $i out of 0..$size" }
            return when (kind) {
                ValueKind.BOOLEAN -> PageValues(kind, indices.size, booleans = BooleanArray(indices.size) { booleans!![indices[it]] })
                ValueKind.INT -> PageValues(kind, indices.size, ints = IntArray(indices.size) { ints!![indices[it]] })
                ValueKind.LONG -> PageValues(kind, indices.size, longs = LongArray(indices.size) { longs!![indices[it]] })
                ValueKind.FLOAT -> PageValues(kind, indices.size, floats = FloatArray(indices.size) { floats!![indices[it]] })
                ValueKind.DOUBLE -> PageValues(kind, indices.size, doubles = DoubleArray(indices.size) { doubles!![indices[it]] })
                // The same String for the same entry: the rows share it
                ValueKind.STRING, ValueKind.BINARY -> PageValues(kind, indices.size, objects = Array(indices.size) { objects!![indices[it]] })
            }
        }

        companion object {
            /** [count] PLAIN encoded values of the type of [column] at bytes[position, end). */
            fun plain(column: ParquetColumn, bytes: ByteArray, position: Int, end: Int, count: Int): PageValues {
                val kind = column.kind
                return when (column.physicalType) {
                    PhysicalType.BOOLEAN -> PageValues(kind, count, booleans = BooleanArray(count).also { Plain.booleans(bytes, position, count, it, 0) })
                    PhysicalType.INT32 -> PageValues(kind, count, ints = IntArray(count).also { Plain.ints(bytes, position, count, it, 0) })
                    PhysicalType.INT64 -> PageValues(kind, count, longs = LongArray(count).also { Plain.longs(bytes, position, count, it, 0) })
                    PhysicalType.INT96 -> {
                        require(position + count.toLong() * 12 <= end) { "Truncated INT96 values" }
                        // Nanoseconds of the day, then the Julian day: as milliseconds since 1970
                        PageValues(kind, count, longs = LongArray(count) {
                            val at = position + it * 12
                            val nanos = LittleEndian.long(bytes, at)
                            val day = LittleEndian.int(bytes, at + 8).toLong()
                            (day - 2440588L) * 86_400_000L + nanos / 1_000_000L
                        })
                    }
                    PhysicalType.FLOAT -> PageValues(kind, count, floats = FloatArray(count).also { Plain.floats(bytes, position, count, it, 0) })
                    PhysicalType.DOUBLE -> PageValues(kind, count, doubles = DoubleArray(count).also { Plain.doubles(bytes, position, count, it, 0) })
                    PhysicalType.BYTE_ARRAY -> {
                        var p = position
                        objects(column, count) {
                            require(p + 4 <= end) { "Truncated BYTE_ARRAY values" }
                            val length = LittleEndian.int(bytes, p)
                            require(length >= 0 && p + 4 + length <= end) { "Truncated BYTE_ARRAY values" }
                            p += 4 + length
                            if (kind == ValueKind.STRING) bytes.decodeToString(p - length, p) else bytes.copyOfRange(p - length, p)
                        }
                    }
                    PhysicalType.FIXED_LEN_BYTE_ARRAY -> {
                        val width = column.leaf.typeLength ?: throw IllegalArgumentException("No length for ${column.name}")
                        require(position + count.toLong() * width <= end) { "Truncated FIXED_LEN_BYTE_ARRAY values" }
                        PageValues(kind, count, objects = Array(count) { bytes.copyOfRange(position + it * width, position + (it + 1) * width) })
                    }
                    else -> throw IllegalArgumentException("Unknown physical type ${column.physicalType}")
                }
            }

            /** Byte arrays (as strings for a text column) made by [value]. */
            inline fun objects(column: ParquetColumn, count: Int, value: (Int) -> Any): PageValues {
                val array = arrayOfNulls<Any?>(count)
                for (i in 0 until count) {
                    val v = value(i)
                    array[i] = if (column.kind == ValueKind.STRING && v is ByteArray) v.decodeToString() else v
                }
                return PageValues(column.kind, count, objects = array)
            }
        }
    }
}
