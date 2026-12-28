/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.compression.Brotli
import org.molap.compression.Gzip
import org.molap.compression.Snappy
import org.molap.compression.Zstd
import org.molap.io.ByteBuilder
import org.molap.io.LittleEndian
import org.molap.io.RandomAccessSink
import org.molap.dataframe.ParallelGroups
import org.molap.dataframe.doubleChunks
import org.molap.dataframe.inBlocks
import org.molap.dataframe.inLaneBlocks
import org.molap.dataframe.noRows
import org.molap.dataframe.overBlocks
import org.molap.dataframe.overChunks
import org.molap.dataframe.overRows
import org.molap.dataframe.statisticsOfLanes

/**
 * A column to write: a primitive or, if [isList], a list of primitives, all optional.
 *
 * @author Luc Girardin
 */
class ColumnSpec(
    val name: String,
    val physicalType: Int,
    val logicalType: LogicalType? = null,
    val convertedType: Int? = null,
    val typeLength: Int? = null,
    val isList: Boolean = false,
) {
    internal val leaf = SchemaElement(if (isList) "element" else name, physicalType, typeLength, Repetition.OPTIONAL, null, convertedType, logicalType = logicalType)

    internal val column = ParquetColumn(name, 0, leaf, leaf, if (isList) 3 else 1, if (isList) 1 else 0, if (isList) 1 else 0)

    /** What the values are. */
    val kind: ValueKind get() = column.kind
}

/**
 * How a [ParquetWriter] writes its pages.
 *
 * @author Luc Girardin
 */
class ParquetOptions(
    /**
     * [Codec.BROTLI] (the default: 6% smaller than gzip on the documents of the applications),
     * [Codec.ZSTD] (several times faster, a little larger), [Codec.GZIP], [Codec.SNAPPY] or [Codec.UNCOMPRESSED].
     */
    val codec: Int = Codec.BROTLI,
    /** The quality of Brotli (0..11, 5 by default), or the level of zstd (1..22, 3 by default) or of gzip (1..9, 6 by default). */
    val level: Int = when (codec) {
        Codec.BROTLI -> 5
        Codec.ZSTD -> Zstd.DEFAULT_LEVEL
        else -> 6
    },
    /** The size of the data pages before compression. */
    val pageSize: Int = 1 shl 20,
    /** Whether to encode with a dictionary the columns whose distinct values make it worth it. */
    val dictionary: Boolean = true,
    /**
     * The largest dictionary (bytes) of a column chunk of numbers: once its distinct values reach it, the rest of the
     * chunk is PLAIN encoded (as pyarrow's `dictionary_pagesize_limit`, whose default this is).
     */
    val dictionarySize: Int = 1 shl 20,
    /**
     * The largest dictionary (bytes) of a column chunk of strings or binary values, past which the rest of the chunk is
     * PLAIN encoded. Larger than [dictionarySize]: long values that repeat (a geometry as WKB, the same territory from
     * year to year) keep their dictionary, which makes such columns 4 to 50 times smaller.
     * The dictionary refers to the values of the chunk, held in memory anyway, and is only kept when the
     * values repeat (at most one distinct value for two); pyarrow and DuckDB read dictionaries of this size.
     */
    val byteArrayDictionarySize: Int = 64 shl 20,
    /** DELTA_BINARY_PACKED for the integers not dictionary encoded (sorted keys, timestamps), rather than PLAIN. */
    val deltaIntegers: Boolean = false,
    /** BYTE_STREAM_SPLIT for the floating point values not dictionary encoded, rather than PLAIN. */
    val byteStreamSplit: Boolean = false,
    /**
     * Whether the NaN of floating point columns are written as nulls, as pandas writes them through pyarrow (its NaN
     * stand for missing values), rather than as NaN.
     */
    val nanAsNull: Boolean = false,
    val createdBy: String = "Macrofocus molap",
)

/**
 * Writes a Parquet file to a [RandomAccessSink], row group after row group ([writeRowGroup]), then its footer
 * ([finish]): data pages v1 with RLE definition levels, PLAIN or dictionary encoded values, the statistics (minimum,
 * maximum, null count) of each chunk, and the key-value metadata of the footer. The pages are compressed one by one.
 *
 * @author Luc Girardin
 */
class ParquetWriter(private val sink: RandomAccessSink, val columns: List<ColumnSpec>, private val options: ParquetOptions = ParquetOptions()) {
    private val start = sink.position
    private val rowGroups = ArrayList<RowGroup>()
    private var rows = 0L

    init {
        sink.write(ParquetFile.MAGIC)
    }

    /**
     * Writes a row group of [rowCount] rows, with the values of each column given by [values] (by its index). The
     * columns are taken, encoded and compressed in parallel where the platform can ([parallelMap]), so [values] may be
     * called from several threads at once; each column is encoded into memory, then all are written in order.
     */
    fun writeRowGroup(rowCount: Int, values: (Int) -> ColumnValues) {
        val encoded = parallelMap(columns.indices.toList()) { i ->
            val spec = columns[i]
            val v = values(i)
            require(v.rowCount == rowCount) { "${v.rowCount} values for $rowCount rows in ${spec.name}" }
            require(v.kind == spec.kind) { "${v.kind} values for the ${spec.kind} column ${spec.name}" }
            ChunkWriter(spec, v).write()
        }
        val chunks = ArrayList<ColumnChunk>(columns.size)
        val groupIndexes = ArrayList<Pair<ColumnIndex?, OffsetIndex>>(columns.size)
        var uncompressed = 0L
        var compressed = 0L
        val groupOffset = sink.position - start
        // the row group's bytes at once in a sink in memory
        (sink as? org.molap.io.ByteArraySink)?.reserve(encoded.sumOf { it.bytes.position })
        for (encodedChunk in encoded) {
            // The offsets of the chunk were relative to its start
            val base = sink.position - start
            encodedChunk.bytes.writeTo(sink)
            val relative = encodedChunk.chunk
            val meta = relative.metaData!!
            val chunk = ColumnChunk(null, base + relative.fileOffset, meta.copy(
                dataPageOffset = base + meta.dataPageOffset,
                dictionaryPageOffset = meta.dictionaryPageOffset?.let { base + it },
            ))
            chunks += chunk
            groupIndexes += encodedChunk.columnIndex to OffsetIndex(encodedChunk.pages.map { it.copy(offset = base + it.offset) })
            uncompressed += meta.totalUncompressedSize
            compressed += meta.totalCompressedSize
        }
        rowGroups += RowGroup(chunks, uncompressed, rowCount.toLong(), groupOffset, compressed, rowGroups.size)
        indexes += groupIndexes
        rows += rowCount
    }

    /** The page index of each column chunk of each row group, written before the footer. */
    private val indexes = ArrayList<List<Pair<ColumnIndex?, OffsetIndex>>>()

    /**
     * Writes the page index (the column indexes of all the chunks, then their offset indexes, as parquet-java does) and
     * the footer, with [keyValues] as its key-value metadata.
     */
    fun finish(keyValues: Map<String, String> = emptyMap()) {
        val columnIndexes = indexes.map { group ->
            group.map { (columnIndex, _) ->
                columnIndex?.let { index -> ParquetThrift.writeColumnIndex(index).let { bytes -> (sink.position - start) to bytes.size.also { sink.write(bytes) } } }
            }
        }
        val offsetIndexes = indexes.map { group ->
            group.map { (_, offsetIndex) -> ParquetThrift.writeOffsetIndex(offsetIndex).let { bytes -> (sink.position - start) to bytes.size.also { sink.write(bytes) } } }
        }
        val indexed = rowGroups.mapIndexed { g, group ->
            group.copy(columns = group.columns.mapIndexed { c, chunk ->
                chunk.copy(
                    offsetIndexOffset = offsetIndexes[g][c].first, offsetIndexLength = offsetIndexes[g][c].second,
                    columnIndexOffset = columnIndexes[g][c]?.first, columnIndexLength = columnIndexes[g][c]?.second,
                )
            })
        }
        val schema = ArrayList<SchemaElement>()
        schema += SchemaElement("schema", numChildren = columns.size)
        for (spec in columns) {
            if (spec.isList) {
                schema += SchemaElement(spec.name, repetition = Repetition.OPTIONAL, numChildren = 1, convertedType = ConvertedType.LIST, logicalType = LogicalType.ListType)
                schema += SchemaElement("list", repetition = Repetition.REPEATED, numChildren = 1)
            }
            schema += spec.leaf
        }
        val metadata = FileMetaData(
            version = 2, schema = schema, numRows = rows, rowGroups = indexed,
            keyValueMetadata = keyValues.map { KeyValue(it.key, it.value) }.ifEmpty { null },
            createdBy = options.createdBy, columnOrders = columns.size,
        )
        val footer = ParquetThrift.writeFileMetaData(metadata)
        sink.write(footer)
        val length = ByteArray(4)
        LittleEndian.putInt(length, 0, footer.size)
        sink.write(length)
        sink.write(ParquetFile.MAGIC)
    }

    private fun compress(page: ByteArray, length: Int): ByteArray = when (options.codec) {
        Codec.UNCOMPRESSED -> page.copyOf(length)
        Codec.GZIP -> Gzip.compress(page, 0, length, options.level)
        Codec.SNAPPY -> Snappy.compress(page, 0, length)
        Codec.BROTLI -> Brotli.compress(page, 0, length, options.level)
        Codec.ZSTD -> Zstd.compress(page, 0, length, options.level)
        else -> throw UnsupportedOperationException("Parquet pages cannot be compressed with codec ${options.codec}")
    }

    /** The bytes of an encoded column chunk, its metadata (offsets relative to it) and its page index. */
    private class EncodedChunk(val bytes: org.molap.io.ByteArraySink, val chunk: ColumnChunk, val pages: List<PageLocation>, val columnIndex: ColumnIndex?)

    /** A data page: its bytes compressed, their size before, its statistics. */
    private class EncodedPage(val size: Int, val compressed: ByteArray, val statistics: Statistics)

    /** Writes the chunk of a column in a row group: its dictionary page, if any, and its data pages. */
    private inner class ChunkWriter(private val spec: ColumnSpec, private val values: ColumnValues) {
        /** The bytes of the chunk; the offsets are relative to its start. */
        private val out = org.molap.io.ByteArraySink(1 shl 16)

        private val kind = spec.kind
        private val rowCount = values.rowCount

        /** The number of levels (rows, or list entries) and of the values with an element. */
        private val levelCount: Int
        private val definition: IntArray
        private val repetition: IntArray?

        /** For each level with a value, its index in the arrays of [values]; -1 otherwise. */
        private val valueIndex: IntArray

        /**
         * Whether each row has a value (none null, nor a NaN written as one; not a list), each level then its own index:
         * the pages are encoded and their statistics taken from the arrays of the values, without a look at each level.
         */
        private val dense: Boolean = !spec.isList && values.present == null && !(options.nanAsNull && (kind == ValueKind.DOUBLE || kind == ValueKind.FLOAT))

        init {
            if (spec.isList) {
                val offsets = values.offsets!!
                var count = 0
                for (r in 0 until rowCount) count += maxOf(1, offsets[r + 1] - offsets[r])
                levelCount = count
                definition = IntArray(count)
                repetition = IntArray(count)
                valueIndex = noRows(count)
                var l = 0
                for (r in 0 until rowCount) {
                    val from = offsets[r]
                    val to = offsets[r + 1]
                    if (!values.isPresent(r)) {
                        definition[l++] = 0
                    } else if (to == from) {
                        definition[l++] = 1
                    } else {
                        for (e in from until to) {
                            repetition[l] = if (e == from) 0 else 1
                            val present = (values.elementPresent == null || values.elementPresent[e]) && !isNullNaN(e)
                            definition[l] = if (present) 3 else 2
                            if (present) valueIndex[l] = e
                            l++
                        }
                    }
                }
            } else {
                levelCount = rowCount
                repetition = null
                val definition = IntArray(rowCount)
                val valueIndex = IntArray(rowCount)
                // each row its own, else in chunks of the rows (in parallel where overChunks is)
                if (dense) {
                    definition.fill(1)
                    inLaneBlocks(0, rowCount) { from, to -> ownIndices(valueIndex, from, to) }
                } else overChunks(rowCount, doubleChunks(rowCount)) { _, from, to ->
                    for (r in from until to) {
                        val present = values.isPresent(r) && !isNullNaN(r)
                        definition[r] = if (present) 1 else 0
                        valueIndex[r] = if (present) r else -1
                    }
                }
                this.definition = definition
                this.valueIndex = valueIndex
            }
        }

        /** Whether the value at index [v] of [values] is a NaN written as a null ([ParquetOptions.nanAsNull]). */
        private fun isNullNaN(v: Int): Boolean = options.nanAsNull && when (kind) {
            ValueKind.DOUBLE -> values.doubles!![v].isNaN()
            ValueKind.FLOAT -> values.floats!![v].isNaN()
            else -> false
        }

        fun write(): EncodedChunk {
            val chunkStart = 0L
            var uncompressedTotal = 0L
            var compressedTotal = 0L
            val encodings = LinkedHashSet<Int>()
            val dictionary = if (options.dictionary && kind != ValueKind.BOOLEAN) buildDictionary() else null
            var dictionaryOffset: Long? = null
            if (dictionary != null) {
                dictionaryOffset = out.position
                val entries = dictionary.entries
                val body = ByteBuilder(1024)
                for (i in 0 until entries.size) plainValue(body, entries, i)
                val (u, c) = writePage(PageHeader(PageType.DICTIONARY_PAGE, body.size, 0, dictionaryPageHeader = DictionaryPageHeader(entries.size, Encoding.PLAIN)), body)
                uncompressedTotal += u
                compressedTotal += c
                encodings += Encoding.PLAIN
                encodings += Encoding.RLE_DICTIONARY
                // The dictionary indices of the levels with a value, up to where the dictionary was full
                val covered = dictionary.covered
                pages(Encoding.RLE_DICTIONARY, 0, covered) { from, to, body -> dictionaryPage(body, from, to, dictionary.indices, entries.size) }
                    .forEach { (u2, c2) -> uncompressedTotal += u2; compressedTotal += c2 }
                // The rest of the chunk without it, as pyarrow falls back
                if (covered < levelCount) {
                    val encoding = valuesEncoding()
                    encodings += encoding
                    pages(encoding, covered, levelCount) { from, to, body -> valuesPage(body, from, to, encoding) }
                        .forEach { (u2, c2) -> uncompressedTotal += u2; compressedTotal += c2 }
                }
            } else {
                val encoding = valuesEncoding()
                encodings += encoding
                pages(encoding) { from, to, body -> valuesPage(body, from, to, encoding) }
                    .forEach { (u, c) -> uncompressedTotal += u; compressedTotal += c }
            }
            encodings += Encoding.RLE
            val dataOffset = firstDataPage!!
            val statistics = statistics()
            val geospatial = if (spec.logicalType is LogicalType.GeometryType || spec.logicalType is LogicalType.GeographyType) geospatialStatistics() else null
            val meta = ColumnMetaData(
                type = spec.physicalType, encodings = encodings.toList(), pathInSchema = if (spec.isList) listOf(spec.name, "list", "element") else listOf(spec.name),
                codec = options.codec, numValues = levelCount.toLong(), totalUncompressedSize = uncompressedTotal, totalCompressedSize = compressedTotal,
                dataPageOffset = dataOffset, dictionaryPageOffset = dictionaryOffset, statistics = statistics,
                geospatialStatistics = geospatial,
            )
            return EncodedChunk(out, ColumnChunk(null, chunkStart, meta), pageLocations, columnIndex())
        }

        /** The encoding of the values that are not dictionary encoded. */
        private fun valuesEncoding(): Int = when {
            options.deltaIntegers && (kind == ValueKind.INT || kind == ValueKind.LONG) -> Encoding.DELTA_BINARY_PACKED
            options.byteStreamSplit && (kind == ValueKind.FLOAT || kind == ValueKind.DOUBLE) -> Encoding.BYTE_STREAM_SPLIT
            else -> Encoding.PLAIN
        }

        /** The data pages written, their offsets relative to the chunk, for the offset index. */
        private val pageLocations = ArrayList<PageLocation>()

        /** The statistics of each data page, for the column index. */
        private val pageStatistics = ArrayList<Statistics>()

        /**
         * The column index of the chunk: the bounds and null counts of each page, and whether they are sorted. None for
         * raw binary values (images, geometries), whose order means nothing, nor for lists.
         */
        private fun columnIndex(): ColumnIndex? {
            if (kind == ValueKind.BINARY || spec.isList) return null
            val nullPages = pageStatistics.map { it.minValue == null }
            // A page with values but no bounds (only NaN): no column index, rather than wrong bounds
            if (pageStatistics.indices.any { i -> nullPages[i] && (pageStatistics[i].nullCount ?: 0L) < pageLevels[i] }) return null
            val mins = pageStatistics.map { it.minValue ?: ByteArray(0) }
            val maxs = pageStatistics.map { it.maxValue ?: ByteArray(0) }
            return ColumnIndex(nullPages, mins, maxs, boundaryOrder(nullPages, mins, maxs), pageStatistics.map { it.nullCount ?: 0L })
        }

        /** The number of levels of each data page. */
        private val pageLevels = ArrayList<Int>()

        /** Whether the bounds of the pages with values go up, or down, from one page to the next. */
        private fun boundaryOrder(nullPages: List<Boolean>, mins: List<ByteArray>, maxs: List<ByteArray>): Int {
            val pages = nullPages.indices.filter { !nullPages[it] }
            if (pages.size < 2) return BoundaryOrder.ASCENDING
            var ascending = true
            var descending = true
            for (k in 1 until pages.size) {
                val (a, b) = pages[k - 1] to pages[k]
                val minOrder = compareValues(mins[a], mins[b])
                val maxOrder = compareValues(maxs[a], maxs[b])
                if (minOrder > 0 || maxOrder > 0) ascending = false
                if (minOrder < 0 || maxOrder < 0) descending = false
            }
            return when {
                ascending -> BoundaryOrder.ASCENDING
                descending -> BoundaryOrder.DESCENDING
                else -> BoundaryOrder.UNORDERED
            }
        }

        /** Compares two plain encoded bounds by the type of the column. */
        private fun compareValues(a: ByteArray, b: ByteArray): Int = when (kind) {
            ValueKind.INT -> LittleEndian.int(a, 0).compareTo(LittleEndian.int(b, 0))
            ValueKind.LONG -> LittleEndian.long(a, 0).compareTo(LittleEndian.long(b, 0))
            ValueKind.FLOAT -> Float.fromBits(LittleEndian.int(a, 0)).compareTo(Float.fromBits(LittleEndian.int(b, 0)))
            ValueKind.DOUBLE -> Double.fromBits(LittleEndian.long(a, 0)).compareTo(Double.fromBits(LittleEndian.long(b, 0)))
            ValueKind.BOOLEAN -> a[0].compareTo(b[0])
            else -> compareUnsigned(a, b)
        }

        private var firstDataPage: Long? = null

        /**
         * Writes the data pages of the levels [start, end) (a row starts at each), of about [ParquetOptions.pageSize]
         * bytes each, with the values written by [body]: the pages encoded one after another (strings, whose pages share
         * what they encoded) or in parallel (the others), compressed in parallel where the platform can
         * ([parallelMap]), and written in order.
         */
        private fun pages(encoding: Int, start: Int = 0, end: Int = levelCount, body: (from: Int, to: Int, out: ByteBuilder) -> Unit): List<Pair<Long, Long>> {
            // the levels of each page, and the first row of each
            val bounds = ArrayList<Int>()
            val firstRows = ArrayList<Long>()
            val perPage = maxOf(1, options.pageSize / bytesPerValue())
            var from = start
            var row = if (repetition == null) start.toLong() else (0 until start).count { repetition[it] == 0 }.toLong()
            do {
                var to = minOf(end, from + perPage)
                // A page starts with a row (the page index locates pages by row): a list is not split between pages
                if (repetition != null) while (to < end && repetition[to] != 0) to++
                bounds += from
                firstRows += row
                row += if (repetition == null) (to - from).toLong() else (from until to).count { repetition[it] == 0 }.toLong()
                from = to
            } while (from < end)
            bounds += end
            val count = bounds.size - 1
            // the pages of strings: their bounds computed apart, taken into the chunk's in order
            val strings = kind == ValueKind.STRING
            val stringBounds = arrayOfNulls<StringBounds>(count)
            fun encode(i: Int): Pair<ByteBuilder, Statistics> {
                val f = bounds[i]
                val t = bounds[i + 1]
                val page = ByteBuilder(minOf(options.pageSize, (t - f) * 8 + 64) + 16)
                if (repetition != null) levels(page, repetition, f, t, 1)
                levels(page, definition, f, t, if (spec.isList) 3 else 1)
                encodePage(f, t)
                body(f, t, page)
                if (strings) stringBounds[i] = stringBounds(f, t)
                val statistics = statistics(f, t, forPage = true, bounds = stringBounds[i])
                pageBytes = null
                return page to statistics
            }
            fun compressed(encoded: Pair<ByteBuilder, Statistics>): EncodedPage {
                val (page, statistics) = encoded
                return EncodedPage(page.size, compress(page.buffer(), page.size), statistics)
            }
            // one after the other where the strings of a page are encoded for it ([pageBytes]), and for binary values
            val sequential = kind == ValueKind.BINARY || (strings && codes == null)
            // compressed at once where encoded in parallel: the bytes of a page still in the cache of its thread, and not held
            // for all the pages together
            val encoded = if (sequential) parallelMap(List(count) { encode(it) }) { compressed(it) } else parallelMap((0 until count).toList()) { compressed(encode(it)) }
            for (i in 0 until count) {
                pageStatistics += encoded[i].statistics
                pageLevels += bounds[i + 1] - bounds[i]
                stringBounds[i]?.let { addToChunk(it) }
            }
            if (firstDataPage == null) firstDataPage = out.position
            // room for the pages and their headers at once
            out.reserve(encoded.sumOf { it.compressed.size + 64L })
            return (0 until count).map { i ->
                val offset = out.position
                val page = encoded[i]
                writeCompressed(PageHeader(PageType.DATA_PAGE, page.size, 0, dataPageHeader = DataPageHeader(bounds[i + 1] - bounds[i], encoding, Encoding.RLE, Encoding.RLE)), page.size, page.compressed).also { (_, size) ->
                    pageLocations += PageLocation(offset, size.toInt(), firstRows[i])
                }
            }
        }

        /** The levels [from, to), RLE encoded after their length. */
        private fun levels(out: ByteBuilder, levels: IntArray, from: Int, to: Int, max: Int) {
            val lengthAt = out.size
            out.int(0)
            if (dense && to - from >= 8) {
                // a single run of ones, as Hybrid.encode writes it
                Hybrid.varint(out, (to - from).toLong() shl 1)
                out.byte(1)
            } else {
                val slice = if (from == 0) levels else levels.copyOfRange(from, to)
                Hybrid.encode(slice, to - from, bitWidth(max), out)
            }
            LittleEndian.putInt(out.buffer(), lengthAt, out.size - lengthAt - 4)
        }

        private fun bytesPerValue(): Int = when (kind) {
            ValueKind.BOOLEAN -> 1
            ValueKind.INT, ValueKind.FLOAT -> 4
            ValueKind.LONG, ValueKind.DOUBLE -> 8
            ValueKind.STRING, ValueKind.BINARY -> {
                // The average length of a sample of the values
                var total = 0L
                var n = 0
                var i = 0
                while (i < levelCount && n < 1000) {
                    val v = valueIndex[i]
                    if (v >= 0) {
                        total += 4 + byteLength(if (codes != null) sourceDictionary!![codes[v]] else values.objects!![v])
                        n++
                    }
                    i += maxOf(1, levelCount / 1000)
                }
                if (n == 0) 4 else maxOf(4, (total / n).toInt())
            }
        }

        /** Compresses and writes a page; returns its uncompressed and compressed sizes, header included. */
        private fun writePage(header: PageHeader, body: ByteBuilder): Pair<Long, Long> =
            writeCompressed(header, body.size, compress(body.buffer(), body.size))

        /** Writes a compressed page after its header; returns its uncompressed and compressed sizes, header included. */
        private fun writeCompressed(header: PageHeader, size: Int, compressed: ByteArray): Pair<Long, Long> {
            val h = ParquetThrift.writePageHeader(PageHeader(header.type, size, compressed.size, header.dataPageHeader, header.dictionaryPageHeader))
            out.write(h)
            out.write(compressed)
            return (h.size + size).toLong() to (h.size + compressed.size).toLong()
        }

        private fun valuesPage(out: ByteBuilder, from: Int, to: Int, encoding: Int) {
            when (encoding) {
                Encoding.DELTA_BINARY_PACKED -> {
                    val longs = LongArray(to - from)
                    var n = 0
                    for (l in from until to) {
                        val v = valueIndex[l]
                        if (v >= 0) longs[n++] = if (kind == ValueKind.INT) values.ints!![v].toLong() else values.longs!![v]
                    }
                    DeltaBinaryPacked.encode(longs, n, out, kind == ValueKind.INT)
                }
                Encoding.BYTE_STREAM_SPLIT -> {
                    val width = if (kind == ValueKind.FLOAT) 4 else 8
                    val plain = ByteBuilder((to - from) * width)
                    var n = 0
                    for (l in from until to) {
                        val v = valueIndex[l]
                        if (v >= 0) {
                            plainValue(plain, v)
                            n++
                        }
                    }
                    ByteStreamSplit.encode(plain.buffer(), n, width, out)
                }
                else -> {
                    if (kind == ValueKind.BOOLEAN) {
                        var bits = 0
                        var count = 0
                        for (l in from until to) {
                            val v = valueIndex[l]
                            if (v < 0) continue
                            if (values.booleans!![v]) bits = bits or (1 shl count)
                            if (++count == 8) {
                                out.byte(bits)
                                bits = 0
                                count = 0
                            }
                        }
                        if (count > 0) out.byte(bits)
                    } else if (kind == ValueKind.INT || kind == ValueKind.LONG || kind == ValueKind.FLOAT || kind == ValueKind.DOUBLE) {
                        // numbers of a fixed width: written straight into the page's array
                        val width = if (kind == ValueKind.INT || kind == ValueKind.FLOAT) 4 else 8
                        val bytes = out.reserve((to - from) * width)
                        var p = out.size
                        val valueIndex = valueIndex
                        if (dense) {
                            val start = p
                            when (kind) {
                                ValueKind.INT -> { val x = values.ints!!; inLaneBlocks(from, to) { a, b -> putInts(x, a, b, bytes, start + (a - from) * 4) } }
                                ValueKind.LONG -> { val x = values.longs!!; inLaneBlocks(from, to) { a, b -> putLongs(x, a, b, bytes, start + (a - from) * 8) } }
                                ValueKind.FLOAT -> { val x = values.floats!!; inLaneBlocks(from, to) { a, b -> putFloats(x, a, b, bytes, start + (a - from) * 4) } }
                                else -> { val x = values.doubles!!; inLaneBlocks(from, to) { a, b -> putDoubles(x, a, b, bytes, start + (a - from) * 8) } }
                            }
                            p += (to - from) * width
                        } else when (kind) {
                            ValueKind.INT -> { val x = values.ints!!; for (l in from until to) { val v = valueIndex[l]; if (v >= 0) { LittleEndian.putInt(bytes, p, x[v]); p += 4 } } }
                            ValueKind.FLOAT -> { val x = values.floats!!; for (l in from until to) { val v = valueIndex[l]; if (v >= 0) { LittleEndian.putInt(bytes, p, x[v].toRawBits()); p += 4 } } }
                            ValueKind.LONG -> { val x = values.longs!!; for (l in from until to) { val v = valueIndex[l]; if (v >= 0) { LittleEndian.putLong(bytes, p, x[v]); p += 8 } } }
                            else -> { val x = values.doubles!!; for (l in from until to) { val v = valueIndex[l]; if (v >= 0) { LittleEndian.putLong(bytes, p, x[v].toRawBits()); p += 8 } } }
                        }
                        out.advance(p - out.size)
                    } else {
                        for (l in from until to) {
                            val v = valueIndex[l]
                            if (v >= 0) {
                                if (kind == ValueKind.STRING) plainObject(out, bytesAt(l, v)) else plainValue(out, v)
                            }
                        }
                    }
                }
            }
        }

        private fun dictionaryPage(out: ByteBuilder, from: Int, to: Int, indices: IntArray, entries: Int) {
            var n = to - from
            val selected = if (dense) indices.copyOfRange(from, to) else IntArray(n)
            if (!dense) {
                n = 0
                for (l in from until to) {
                    val v = valueIndex[l]
                    if (v >= 0) selected[n++] = indices[v]
                }
            }
            val width = bitWidth(maxOf(0, entries - 1))
            out.byte(width)
            Hybrid.encode(selected, n, width, out)
        }

        /** The PLAIN encoding of the value at index [v] of [values]. */
        private fun plainValue(out: ByteBuilder, v: Int) {
            when (kind) {
                ValueKind.INT -> out.int(values.ints!![v])
                ValueKind.LONG -> out.long(values.longs!![v])
                ValueKind.FLOAT -> out.int(values.floats!![v].toRawBits())
                ValueKind.DOUBLE -> out.long(values.doubles!![v].toRawBits())
                ValueKind.STRING, ValueKind.BINARY -> if (codes != null) plainObject(out, sourceDictionary!![codes[v]]) else plainObject(out, values.objects!![v])
                ValueKind.BOOLEAN -> out.byte(if (values.booleans!![v]) 1 else 0)
            }
        }

        private fun plainValue(out: ByteBuilder, entries: Entries, i: Int) {
            when (kind) {
                ValueKind.INT -> out.int(entries.ints[i])
                ValueKind.LONG -> out.long(entries.longs[i])
                ValueKind.FLOAT -> out.int(entries.ints[i])
                ValueKind.DOUBLE -> out.long(entries.longs[i])
                else -> plainObject(out, entries.objects[i])
            }
        }

        private fun plainObject(out: ByteBuilder, value: Any?) {
            val bytes = bytesOf(value)
            if (spec.physicalType == PhysicalType.FIXED_LEN_BYTE_ARRAY) {
                out.bytes(bytes)
            } else {
                out.int(bytes.size)
                out.bytes(bytes)
            }
        }

        /** The distinct values of a chunk, in order of appearance, by their bits (floating point values) or equality. */
        private inner class Entries {
            var ints = IntArray(64)
            var longs = LongArray(64)
            var objects = arrayOfNulls<Any?>(64)
            var size = 0
            var bytes = 0L

            fun add(): Int {
                if (size == ints.size || size == longs.size || size == objects.size) {
                    when (kind) {
                        ValueKind.INT, ValueKind.FLOAT -> ints = ints.copyOf(size * 2)
                        ValueKind.LONG, ValueKind.DOUBLE -> longs = longs.copyOf(size * 2)
                        else -> objects = objects.copyOf(size * 2)
                    }
                }
                return size++
            }
        }

        /**
         * The dictionary of a chunk: its [entries], the index in it of each value of the levels it [covers][covered]
         * (by their index in [values]), the levels before [covered] (a row starts there; all the levels unless it was
         * full).
         */
        private inner class Dictionary(val entries: Entries, val indices: IntArray, val covered: Int)

        /** What [dictionaryByKeys] gives when it leaves the dictionary to [buildDictionary]. */
        private val undecided = Dictionary(Entries(), IntArray(0), 0)

        /**
         * The dictionary [buildDictionary] builds (null if not worth it) of the levels of a chunk of a level per row whose
         * values have keys from 0 until [range] ([keyOf] the key of a row), in chunks of the rows (in parallel where
         * [overBlocks] is): the first row of each key in each chunk, the entries in the order of their first rows
         * ([entry] puts the value of a key at an index of the entries), then the entry of each row. [undecided] if a row
         * has no value or the entries, of [bytesOf] bytes each, would fill the dictionary ([limit]): then left to
         * [buildDictionary].
         */
        private inline fun dictionaryByKeys(range: Int, limit: Long, bytesOf: (Int) -> Long, crossinline keyOf: (Int) -> Int, entry: (Entries, Int, Int) -> Unit): Dictionary? {
            val n = levelCount
            val valueIndex = valueIndex
            val chunks = ParallelGroups.chunks(n)
            val firstsOfChunks = overBlocks(n, chunks) { _, from, to ->
                val firsts = noRows(range)
                val incomplete = BooleanArray(1)
                inBlocks(from, to) { a, b ->
                    for (l in a until b) {
                        if (valueIndex[l] != l) { incomplete[0] = true; break }
                        val k = keyOf(l)
                        if (firsts[k] < 0) firsts[k] = l
                    }
                }
                if (incomplete[0]) null else firsts
            }
            // the first row of each key: in the first chunk it appears in
            val firsts = noRows(range)
            for (chunkFirsts in firstsOfChunks) {
                if (chunkFirsts == null) return undecided
                for (k in 0 until range) if (firsts[k] < 0) firsts[k] = chunkFirsts[k]
            }
            var distinct = 0
            for (k in 0 until range) if (firsts[k] >= 0) distinct++
            // the keys in the order of their first rows
            val order = LongArray(distinct)
            var d = 0
            var bytes = 0L
            for (k in 0 until range) if (firsts[k] >= 0) { order[d++] = (firsts[k].toLong() shl 32) or k.toLong(); bytes += bytesOf(k) }
            if (bytes > limit) return undecided
            order.sort()
            // given up where buildDictionary would: after 4096 values, then at each 65536, more than one distinct for two
            var p = 4096
            while (p <= n) {
                // the keys first seen before row p
                var lo = 0
                var hi = distinct
                while (lo < hi) { val mid = (lo + hi) ushr 1; if ((order[mid] ushr 32) < p) lo = mid + 1 else hi = mid }
                if (lo > p / 2) return null
                p = if (p == 4096) 65536 else p + 65536
            }
            if (n == 0 || distinct > n / 2) return null
            val entries = Entries()
            val entryOf = IntArray(range)
            for (i in 0 until distinct) {
                val key = (order[i] and 0xFFFFFFFFL).toInt()
                val index = entries.add()
                entry(entries, index, key)
                entryOf[key] = index
            }
            entries.bytes = bytes
            val indices = IntArray(n)
            overRows(n, chunks) { from, to -> for (l in from until to) indices[l] = entryOf[keyOf(l)] }
            return Dictionary(entries, indices, n)
        }

        /**
         * The dictionary of the chunk, null if not worth it: built until its values exceed [ParquetOptions.dictionarySize]
         * (or [ParquetOptions.byteArrayDictionarySize]), to the end of that row, the rest of the chunk then PLAIN encoded.
         * Given up as soon as the values do not repeat enough, checked after the first values and then regularly. A method
         * for each kind of values: of one for all, 3000 bytecodes, HotSpot had compiled code only after several files, and
         * threw it away again at each kind it had not seen.
         */
        private fun buildDictionary(): Dictionary? {
            // a level per row and keys of a narrow range (integers, strings coded by their own dictionary): in parallel
            if (repetition == null && ParallelGroups.worth(levelCount)) {
                val d = if (kind == ValueKind.INT) dictionaryByValues() else if (codes != null) dictionaryByCodes() else undecided
                if (d !== undecided) return d
            }
            return when (kind) {
                ValueKind.INT -> { val x = values.ints!!; dictionaryOfInts(x).let { if (it === undecided) dictionaryOfNumbers(x.size) else it } }
                ValueKind.LONG -> dictionaryOfNumbers(values.longs!!.size)
                ValueKind.FLOAT -> dictionaryOfNumbers(values.floats!!.size)
                ValueKind.DOUBLE -> dictionaryOfNumbers(values.doubles!!.size)
                else -> if (codes != null) dictionaryOfCodes(codes) else dictionaryOfObjects(values.objects!!)
            }
        }

        /** The [dictionaryByKeys] of integers of a narrow range, a level per row; [undecided] for others. */
        private fun dictionaryByValues(): Dictionary? {
            val ints = values.ints!!
            if (ints.size != levelCount) return undecided
            val (low, high) = rangeOf(ints)
            if (high - low !in 0 until (1L shl 16)) return undecided
            val first = low.toInt()
            return dictionaryByKeys((high - low).toInt() + 1, options.dictionarySize.toLong(), { 4L }, { ints[it] - first }) { e, i, key -> e.ints[i] = key + first }
        }

        /** The [dictionaryByKeys] of strings coded by a dictionary of their own that is not large; [undecided] for others. */
        private fun dictionaryByCodes(): Dictionary? {
            val codes = codes!!
            val source = sourceDictionary
            if (source == null || codes.size != levelCount || source.size > 1 shl 16) return undecided
            return dictionaryByKeys(source.size, options.byteArrayDictionarySize.toLong(), { 4L + byteLength(source[it]) }, { codes[it] }) { e, i, key -> e.objects[i] = source[key] }
        }

        /** The smallest and the largest of the [ints] (the largest smaller if there are none). */
        private fun rangeOf(ints: IntArray): LongArray {
            val bounds = longArrayOf(Long.MAX_VALUE, Long.MIN_VALUE)
            if (ints.isEmpty()) return longArrayOf(0L, -1L)
            inLaneBlocks(0, ints.size) { a, b -> boundsOfInts(ints, a, b, bounds) }
            return bounds
        }

        // The dictionaries of any levels, one level after the other: [full] once the values exceed the size of the
        // dictionary, it then ends with the levels of the row. (Written out in each, not in a function given the entry of a
        // value: the variables it would capture, boxed, slowed the loops.)

        /** Whether the values do not repeat enough for a dictionary, looked at after the first 4096 and then every 65536. */
        private fun repeatTooLittle(present: Int, entries: Entries): Boolean =
            (present == 4096 || present and 0xffff == 0) && entries.size > present / 2

        /** The dictionary built; null if not worth it: it pays for itself with the indices when the values repeat. */
        private fun dictionaryIfWorth(entries: Entries, indices: IntArray, covered: Int, present: Int): Dictionary? =
            if (present == 0 || entries.size > present / 2) null else Dictionary(entries, indices, covered)

        /** Of integers of a narrow range: their entries in an array by value, not hashed; [undecided] for others. */
        private fun dictionaryOfInts(ints: IntArray): Dictionary? {
            val (low, high) = rangeOf(ints)
            if (high - low !in 0 until (1L shl 16)) return undecided
            val first = low.toInt()
            val entryOf = IntArray((high - low).toInt() + 1) { -1 }
            val limit = options.dictionarySize
            val valueIndex = valueIndex
            val repetition = repetition
            val entries = Entries()
            val indices = IntArray(ints.size)
            var present = 0
            var full = false
            var covered = levelCount
            for (l in 0 until levelCount) {
                if (full && (repetition == null || repetition[l] == 0)) {
                    covered = l
                    break
                }
                val v = valueIndex[l]
                if (v < 0) continue
                present++
                val x = ints[v]
                var index = entryOf[x - first]
                if (index < 0) {
                    index = entries.add()
                    entries.ints[index] = x
                    entries.bytes += 4
                    entryOf[x - first] = index
                    if (entries.bytes > limit) full = true
                }
                indices[v] = index
                if (repeatTooLittle(present, entries)) return null
            }
            return dictionaryIfWorth(entries, indices, covered, present)
        }

        /** Of the [count] numbers, by their bits. */
        private fun dictionaryOfNumbers(count: Int): Dictionary? {
            val map = LongIndexMap()
            // read once, not at each level
            val k = kind
            val valueIndex = valueIndex
            val repetition = repetition
            val intValues = values.ints
            val floatValues = values.floats
            val longValues = values.longs
            val doubleValues = values.doubles
            val width = if (k == ValueKind.INT || k == ValueKind.FLOAT) 4 else 8
            val limit = options.dictionarySize
            val entries = Entries()
            val indices = IntArray(count)
            var present = 0
            var full = false
            var covered = levelCount
            for (l in 0 until levelCount) {
                if (full && (repetition == null || repetition[l] == 0)) {
                    covered = l
                    break
                }
                val v = valueIndex[l]
                if (v < 0) continue
                present++
                val key = when (k) {
                    ValueKind.INT -> intValues!![v].toLong()
                    ValueKind.FLOAT -> floatValues!![v].toRawBits().toLong()
                    ValueKind.LONG -> longValues!![v]
                    else -> doubleValues!![v].toRawBits()
                }
                var index = map.get(key)
                if (index < 0) {
                    index = entries.add()
                    if (width == 4) entries.ints[index] = key.toInt() else entries.longs[index] = key
                    entries.bytes += width
                    map.put(key, index)
                    if (entries.bytes > limit) full = true
                }
                indices[v] = index
                if (repeatTooLittle(present, entries)) return null
            }
            return dictionaryIfWorth(entries, indices, covered, present)
        }

        /** Of strings or binary values, from the [codes] of the values' own dictionary: no hashing. */
        private fun dictionaryOfCodes(codes: IntArray): Dictionary? {
            val source = sourceDictionary!!
            val entryOf = noRows(source.size)
            val limit = options.byteArrayDictionarySize
            val valueIndex = valueIndex
            val repetition = repetition
            val entries = Entries()
            val indices = IntArray(codes.size)
            var present = 0
            var full = false
            var covered = levelCount
            for (l in 0 until levelCount) {
                if (full && (repetition == null || repetition[l] == 0)) {
                    covered = l
                    break
                }
                val v = valueIndex[l]
                if (v < 0) continue
                present++
                val code = codes[v]
                var index = entryOf[code]
                if (index < 0) {
                    index = entries.add()
                    entries.objects[index] = source[code]
                    entries.bytes += 4 + byteLength(source[code])
                    if (entries.bytes > limit) full = true
                    entryOf[code] = index
                }
                indices[v] = index
                if (repeatTooLittle(present, entries)) return null
            }
            return dictionaryIfWorth(entries, indices, covered, present)
        }

        /** Of the strings or binary values [objects], hashed. */
        private fun dictionaryOfObjects(objects: Array<out Any?>): Dictionary? {
            val map = HashMap<Any, Int>()
            val limit = options.byteArrayDictionarySize
            val valueIndex = valueIndex
            val repetition = repetition
            val entries = Entries()
            val indices = IntArray(objects.size)
            var present = 0
            var full = false
            var covered = levelCount
            for (l in 0 until levelCount) {
                if (full && (repetition == null || repetition[l] == 0)) {
                    covered = l
                    break
                }
                val v = valueIndex[l]
                if (v < 0) continue
                present++
                val value = objects[v]!!
                val key: Any = if (value is ByteArray) ByteKey(value) else value
                indices[v] = map.getOrPut(key) {
                    val i = entries.add()
                    entries.objects[i] = value
                    entries.bytes += 4 + byteLength(value)
                    if (entries.bytes > limit) full = true
                    i
                }
                if (repeatTooLittle(present, entries)) return null
            }
            return dictionaryIfWorth(entries, indices, covered, present)
        }

        /** The bounding box and the types of the geometries (WKB) of the chunk; null if none can be read. */
        private fun geospatialStatistics(): GeospatialStatistics? {
            val extent = IsoWkb.Extent()
            try {
                for (l in 0 until levelCount) {
                    val v = valueIndex[l]
                    if (v >= 0) (values.objects!![v] as? ByteArray)?.let { IsoWkb.extend(it, extent) }
                }
            } catch (e: IllegalArgumentException) {
                return null
            }
            val box = if (extent.isEmpty) null else BoundingBox(
                extent.xmin, extent.xmax, extent.ymin, extent.ymax,
                extent.zmin.takeIf { extent.hasZ }, extent.zmax.takeIf { extent.hasZ },
                extent.mmin.takeIf { extent.hasM }, extent.mmax.takeIf { extent.hasM },
            )
            return GeospatialStatistics(box, extent.types.sorted())
        }

        /** The UTF-8 bytes of the strings of the page being written, by level from [pageFrom]: encoded once for the page. */
        private var pageBytes: Array<ByteArray?>? = null
        private var pageFrom = 0

        /** The smallest and largest strings of the pages written, and whether one of them was longer than 64 bytes. */
        private var chunkLo: ByteArray? = null
        private var chunkHi: ByteArray? = null
        private var chunkTooLong = false

        /** The codes of the strings in [sourceDictionary], when they come from one ([ColumnValues.codes]). */
        private val codes: IntArray? = values.codes
        private val sourceDictionary: List<Any?>? = values.dictionary

        /** The UTF-8 bytes of the entries of [sourceDictionary], each encoded the first time it is used. */
        private val dictionaryBytes: Array<ByteArray?>? = sourceDictionary?.let { arrayOfNulls(it.size) }

        private fun entryBytes(code: Int): ByteArray =
            dictionaryBytes!![code] ?: bytesOf(sourceDictionary!![code]).also { dictionaryBytes[code] = it }

        /** The smallest and largest strings of some levels (a page), as their UTF-8 bytes, and whether one was longer than 64 bytes. */
        private inner class StringBounds(val lo: ByteArray?, val hi: ByteArray?, val tooLong: Boolean)

        /** The [StringBounds] of the levels [from, to); each distinct string of [sourceDictionary] compared once. */
        private fun stringBounds(from: Int, to: Int): StringBounds {
            var lo: ByteArray? = null
            var hi: ByteArray? = null
            var tooLong = false
            fun take(b: ByteArray) {
                if (b.size > 64) tooLong = true
                lo.let { if (it == null || compareUnsigned(b, it) < 0) lo = b }
                hi.let { if (it == null || compareUnsigned(b, it) > 0) hi = b }
            }
            if (codes != null) {
                val seen = BooleanArray(sourceDictionary!!.size)
                val valueIndex = valueIndex
                inBlocks(from, to) { a, b -> for (l in a until b) { val v = valueIndex[l]; if (v >= 0) seen[codes[v]] = true } }
                for (code in seen.indices) if (seen[code]) take(entryBytes(code))
            } else for (l in from until to) {
                val v = valueIndex[l]
                if (v >= 0) take(bytesAt(l, v))
            }
            return StringBounds(lo, hi, tooLong)
        }

        /** The bounds of a page taken into those of the chunk (in the order of the pages). */
        private fun addToChunk(b: StringBounds) {
            if (b.lo != null && (chunkLo == null || compareUnsigned(b.lo, chunkLo!!) < 0)) chunkLo = b.lo
            if (b.hi != null && (chunkHi == null || compareUnsigned(b.hi, chunkHi!!) > 0)) chunkHi = b.hi
            if (b.tooLong) chunkTooLong = true
        }

        private fun encodePage(from: Int, to: Int) {
            if (kind != ValueKind.STRING || codes != null) return
            val objects = values.objects!!
            pageFrom = from
            pageBytes = Array(to - from) { val v = valueIndex[from + it]; if (v >= 0) bytesOf(objects[v]) else null }
        }

        /** The bytes of the string at level [l] (index [v] of [values]). */
        private fun bytesAt(l: Int, v: Int): ByteArray {
            if (codes != null) return entryBytes(codes[v])
            val page = pageBytes
            if (page != null && l >= pageFrom && l - pageFrom < page.size) page[l - pageFrom]?.let { return it }
            return bytesOf(values.objects!![v])
        }

        /**
         * The statistics of the levels [from, to) (the chunk by default, or a page): the minimum and maximum, plain
         * encoded, and the number of levels without a value. For a page ([forPage]), a long string is truncated to a
         * shorter bound (the column index allows looser bounds); for the chunk, it leaves the bounds out.
         */
        private fun statistics(from: Int = 0, to: Int = levelCount, forPage: Boolean = false, bounds: StringBounds? = null): Statistics {
            // The chunk's statistics of numbers and booleans combined from those of its pages, which cover its levels
            if (!forPage && pageStatistics.isNotEmpty() && pageLevels.sum() == to - from &&
                (kind == ValueKind.INT || kind == ValueKind.LONG || kind == ValueKind.FLOAT || kind == ValueKind.DOUBLE || kind == ValueKind.BOOLEAN)) {
                var lo: ByteArray? = null
                var hi: ByteArray? = null
                var nullCount = 0L
                for (p in pageStatistics) {
                    nullCount += p.nullCount ?: 0L
                    p.minValue?.let { if (lo == null || compareValues(it, lo) < 0) lo = it }
                    p.maxValue?.let { if (hi == null || compareValues(it, hi) > 0) hi = it }
                }
                return Statistics(nullCount = nullCount, minValue = lo, maxValue = hi)
            }
            // The levels without a value: null rows, and for a list, empty or null lists and null elements
            var nullLevels = 0
            if (!dense) for (l in from until to) if (valueIndex[l] < 0) nullLevels++
            val nulls = nullLevels.toLong()
            var min: ByteArray? = null
            var max: ByteArray? = null
            if (dense && to > from && (kind == ValueKind.INT || kind == ValueKind.LONG || kind == ValueKind.DOUBLE)) {
                // [the smallest, the largest]; for doubles with a NaN, the pass that leaves it out below
                val bounds = LongArray(2)
                when (kind) {
                    ValueKind.INT -> {
                        val x = values.ints!!
                        bounds[0] = Long.MAX_VALUE
                        bounds[1] = Long.MIN_VALUE
                        inLaneBlocks(from, to) { a, b -> boundsOfInts(x, a, b, bounds) }
                        return Statistics(nullCount = 0L, minValue = intBytes(bounds[0].toInt()), maxValue = intBytes(bounds[1].toInt()))
                    }
                    ValueKind.LONG -> {
                        val x = values.longs!!
                        bounds[0] = Long.MAX_VALUE
                        bounds[1] = Long.MIN_VALUE
                        inLaneBlocks(from, to) { a, b -> boundsOfLongs(x, a, b, bounds) }
                        return Statistics(nullCount = 0L, minValue = longBytes(bounds[0]), maxValue = longBytes(bounds[1]))
                    }
                    else -> {
                        val (_, lo, hi, nan) = statisticsOfLanes(values.doubles!!, from, to)
                        // a zero minimum is written as -0.0, a zero maximum as +0.0
                        if (nan == 0.0) return Statistics(nullCount = 0L, minValue = longBytes((if (lo == 0.0) -0.0 else lo).toRawBits()), maxValue = longBytes((if (hi == 0.0) 0.0 else hi).toRawBits()))
                    }
                }
            }
            when (kind) {
                ValueKind.INT -> {
                    var lo = Int.MAX_VALUE
                    var hi = Int.MIN_VALUE
                    var any = false
                    for (l in from until to) { val v = valueIndex[l]; if (v >= 0) { val x = values.ints!![v]; if (x < lo) lo = x; if (x > hi) hi = x; any = true } }
                    if (any) { min = intBytes(lo); max = intBytes(hi) }
                }
                ValueKind.LONG -> {
                    var lo = Long.MAX_VALUE
                    var hi = Long.MIN_VALUE
                    var any = false
                    for (l in from until to) { val v = valueIndex[l]; if (v >= 0) { val x = values.longs!![v]; if (x < lo) lo = x; if (x > hi) hi = x; any = true } }
                    if (any) { min = longBytes(lo); max = longBytes(hi) }
                }
                ValueKind.FLOAT -> {
                    var lo = Float.POSITIVE_INFINITY
                    var hi = Float.NEGATIVE_INFINITY
                    var any = false
                    for (l in from until to) { val v = valueIndex[l]; if (v >= 0) { val x = values.floats!![v]; if (!x.isNaN()) { if (x < lo) lo = x; if (x > hi) hi = x; any = true } } }
                    if (any) {
                        // A zero minimum is written as -0.0, a zero maximum as +0.0
                        min = intBytes((if (lo == 0f) -0f else lo).toRawBits())
                        max = intBytes((if (hi == 0f) 0f else hi).toRawBits())
                    }
                }
                ValueKind.DOUBLE -> {
                    var lo = Double.POSITIVE_INFINITY
                    var hi = Double.NEGATIVE_INFINITY
                    var any = false
                    for (l in from until to) { val v = valueIndex[l]; if (v >= 0) { val x = values.doubles!![v]; if (!x.isNaN()) { if (x < lo) lo = x; if (x > hi) hi = x; any = true } } }
                    if (any) {
                        min = longBytes((if (lo == 0.0) -0.0 else lo).toRawBits())
                        max = longBytes((if (hi == 0.0) 0.0 else hi).toRawBits())
                    }
                }
                ValueKind.BOOLEAN -> {
                    var t = false
                    var f = false
                    for (l in from until to) { val v = valueIndex[l]; if (v >= 0) { if (values.booleans!![v]) t = true else f = true } }
                    if (t || f) { min = byteArrayOf(if (f) 0 else 1); max = byteArrayOf(if (t) 1 else 0) }
                }
                ValueKind.STRING -> {
                    // Unsigned byte order of UTF-8 is the order of the code points; long values are left out of the
                    // chunk's statistics, truncated in a page's. The chunk's bounds are those of its pages (they cover
                    // all its levels): the values are encoded once, for their page.
                    var lo: ByteArray? = null
                    var hi: ByteArray? = null
                    var tooLong = false
                    if (forPage) {
                        val b = bounds ?: stringBounds(from, to).also { addToChunk(it) }
                        lo = b.lo
                        hi = b.hi
                    } else {
                        lo = chunkLo
                        hi = chunkHi
                        tooLong = chunkTooLong
                    }
                    if (!tooLong) { min = lo?.let { truncatedMin(it) }; max = hi?.let { truncatedMax(it) } }
                }
                ValueKind.BINARY -> {}
            }
            return Statistics(nullCount = nulls, minValue = min, maxValue = max)
        }

        /** A lower bound of [value] of at most 64 bytes: its prefix, cut between two characters. */
        private fun truncatedMin(value: ByteArray): ByteArray = if (value.size <= 64) value else value.copyOf(utf8Cut(value, 64))

        /**
         * An upper bound of [value] of at most 64 bytes: its prefix with its last character, when ASCII, incremented;
         * the value itself otherwise.
         */
        private fun truncatedMax(value: ByteArray): ByteArray {
            if (value.size <= 64) return value
            val cut = utf8Cut(value, 64)
            for (i in cut - 1 downTo 0) {
                val b = value[i].toInt() and 0xff
                if (b < 0x7f) return value.copyOf(i + 1).also { it[i] = (b + 1).toByte() }
                if (b >= 0x80) break
            }
            return value
        }

        /** The largest length up to [max] that does not cut a UTF-8 character. */
        private fun utf8Cut(value: ByteArray, max: Int): Int {
            var cut = max
            while (cut > 0 && (value[cut].toInt() and 0xc0) == 0x80) cut--
            return cut
        }

        private fun intBytes(v: Int) = ByteArray(4).also { LittleEndian.putInt(it, 0, v) }
        private fun longBytes(v: Long) = ByteArray(8).also { LittleEndian.putLong(it, 0, v) }
    }

    /** A map of longs to indices (-1 when absent), with open addressing: no boxing for the dictionaries of numbers. */
    private class LongIndexMap {
        private var keys = LongArray(1024)
        private var indices = noRows(1024)
        private var size = 0

        private fun slot(key: Long, mask: Int): Int {
            var h = key * -0x61c8864680b583ebL
            h = h xor (h ushr 29)
            return h.toInt() and mask
        }

        fun get(key: Long): Int {
            val mask = keys.size - 1
            var i = slot(key, mask)
            while (true) {
                val index = indices[i]
                if (index < 0 || keys[i] == key) return index
                i = (i + 1) and mask
            }
        }

        fun put(key: Long, index: Int) {
            if ((size + 1) * 2 > keys.size) grow()
            val mask = keys.size - 1
            var i = slot(key, mask)
            while (indices[i] >= 0 && keys[i] != key) i = (i + 1) and mask
            if (indices[i] < 0) size++
            keys[i] = key
            indices[i] = index
        }

        private fun grow() {
            val oldKeys = keys
            val oldIndices = indices
            keys = LongArray(oldKeys.size * 2)
            indices = IntArray(oldKeys.size * 2) { -1 }
            size = 0
            for (i in oldKeys.indices) if (oldIndices[i] >= 0) put(oldKeys[i], oldIndices[i])
        }
    }

    private class ByteKey(val bytes: ByteArray) {
        private val hash = bytes.contentHashCode()
        override fun hashCode(): Int = hash
        override fun equals(other: Any?): Boolean = other is ByteKey && other.bytes.contentEquals(bytes)
    }

    private companion object {
        fun bytesOf(value: Any?): ByteArray = when (value) {
            is ByteArray -> value
            is String -> value.encodeToByteArray()
            null -> ByteArray(0)
            else -> value.toString().encodeToByteArray()
        }

        fun byteLength(value: Any?): Int = when (value) {
            is ByteArray -> value.size
            // The UTF-8 length is at most 3 bytes per character: an estimate is enough for the sizes
            is String -> value.length + 2
            else -> 8
        }

        fun compareUnsigned(a: ByteArray, b: ByteArray): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
                if (d != 0) return d
            }
            return a.size - b.size
        }
    }
}

// The loops over the values of a column without nulls, each a short method called for each block of them ([inLaneBlocks])

private fun ownIndices(into: IntArray, from: Int, to: Int) { for (i in from until to) into[i] = i }

private fun putInts(x: IntArray, from: Int, to: Int, bytes: ByteArray, at: Int) { for (i in from until to) LittleEndian.putInt(bytes, at + (i - from) * 4, x[i]) }
private fun putLongs(x: LongArray, from: Int, to: Int, bytes: ByteArray, at: Int) { for (i in from until to) LittleEndian.putLong(bytes, at + (i - from) * 8, x[i]) }
private fun putFloats(x: FloatArray, from: Int, to: Int, bytes: ByteArray, at: Int) { for (i in from until to) LittleEndian.putInt(bytes, at + (i - from) * 4, x[i].toRawBits()) }
private fun putDoubles(x: DoubleArray, from: Int, to: Int, bytes: ByteArray, at: Int) { for (i in from until to) LittleEndian.putLong(bytes, at + (i - from) * 8, x[i].toRawBits()) }

/** The smallest and the largest of x[from until to] and of the [bounds], put there. */
private fun boundsOfInts(x: IntArray, from: Int, to: Int, bounds: LongArray) {
    var lo = Int.MAX_VALUE
    var hi = Int.MIN_VALUE
    for (i in from until to) { val v = x[i]; if (v < lo) lo = v; if (v > hi) hi = v }
    if (lo < bounds[0]) bounds[0] = lo.toLong()
    if (hi > bounds[1]) bounds[1] = hi.toLong()
}

private fun boundsOfLongs(x: LongArray, from: Int, to: Int, bounds: LongArray) {
    var lo = bounds[0]
    var hi = bounds[1]
    for (i in from until to) { val v = x[i]; if (v < lo) lo = v; if (v > hi) hi = v }
    bounds[0] = lo
    bounds[1] = hi
}
