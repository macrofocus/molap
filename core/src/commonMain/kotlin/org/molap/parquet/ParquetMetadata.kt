/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

/**
 * The physical types of Parquet (parquet.thrift `Type`).
 *
 * @author Luc Girardin
 */
object PhysicalType {
    /** A boolean, in one bit. */
    const val BOOLEAN = 0
    /** A signed integer of 32 bits. */
    const val INT32 = 1
    /** A signed integer of 64 bits. */
    const val INT64 = 2
    /** 96 bits, which older writers held timestamps in (deprecated). */
    const val INT96 = 3
    /** An IEEE floating-point number of 32 bits. */
    const val FLOAT = 4
    /** An IEEE floating-point number of 64 bits. */
    const val DOUBLE = 5
    /** Any number of bytes. */
    const val BYTE_ARRAY = 6
    /** A number of bytes that the schema gives. */
    const val FIXED_LEN_BYTE_ARRAY = 7
}

/**
 * Whether a column has a value in every row, may have none, or may have several (`FieldRepetitionType`).
 *
 * @author Luc Girardin
 */
object Repetition {
    /** A value in every row. */
    const val REQUIRED = 0
    /** A value or null in each row. */
    const val OPTIONAL = 1
    /** Any number of values in each row. */
    const val REPEATED = 2
}

/**
 * `ConvertedType`, the annotations of the older writers, still written for the older readers.
 *
 * @author Luc Girardin
 */
object ConvertedType {
    /** A text in UTF-8. */
    const val UTF8 = 0
    /** A group that is a map. */
    const val MAP = 1
    /** The group of the keys and values of a map. */
    const val MAP_KEY_VALUE = 2
    /** A group that is a list. */
    const val LIST = 3
    /** The name of a value of an enumeration. */
    const val ENUM = 4
    /** A decimal number, whose scale and precision the schema gives. */
    const val DECIMAL = 5
    /** A date, as the number of days from 1970-01-01. */
    const val DATE = 6
    /** A time of day, as the number of milliseconds from midnight. */
    const val TIME_MILLIS = 7
    /** A time of day, as the number of microseconds from midnight. */
    const val TIME_MICROS = 8
    /** A timestamp, as the number of milliseconds from 1970-01-01T00:00 UTC. */
    const val TIMESTAMP_MILLIS = 9
    /** A timestamp, as the number of microseconds from 1970-01-01T00:00 UTC. */
    const val TIMESTAMP_MICROS = 10
    /** An unsigned integer of 8 bits. */
    const val UINT_8 = 11
    /** An unsigned integer of 16 bits. */
    const val UINT_16 = 12
    /** An unsigned integer of 32 bits. */
    const val UINT_32 = 13
    /** An unsigned integer of 64 bits. */
    const val UINT_64 = 14
    /** A signed integer of 8 bits. */
    const val INT_8 = 15
    /** A signed integer of 16 bits. */
    const val INT_16 = 16
    /** A signed integer of 32 bits. */
    const val INT_32 = 17
    /** A signed integer of 64 bits. */
    const val INT_64 = 18
    /** A JSON text. */
    const val JSON = 19
    /** A BSON document. */
    const val BSON = 20
}

/**
 * How the values of a page are encoded (`Encoding`).
 *
 * @author Luc Girardin
 */
object Encoding {
    /** The values one after the other. */
    const val PLAIN = 0
    /** Indices into a dictionary, as older writers named them (deprecated: [RLE_DICTIONARY]). */
    const val PLAIN_DICTIONARY = 2
    /** Runs of equal values and groups of bits, for levels, booleans and indices. */
    const val RLE = 3
    /** Groups of bits, for the levels of older files (deprecated: [RLE]). */
    const val BIT_PACKED = 4
    /** The differences between integers, in groups of bits. */
    const val DELTA_BINARY_PACKED = 5
    /** The lengths of the byte arrays as [DELTA_BINARY_PACKED], then their bytes. */
    const val DELTA_LENGTH_BYTE_ARRAY = 6
    /** Byte arrays without the prefix that each shares with the one before. */
    const val DELTA_BYTE_ARRAY = 7
    /** Indices into the dictionary of the column chunk, encoded as [RLE]. */
    const val RLE_DICTIONARY = 8
    /** The first bytes of all the values, then their second ones, and so on. */
    const val BYTE_STREAM_SPLIT = 9
}

/**
 * How the pages of a column chunk are compressed (`CompressionCodec`).
 *
 * @author Luc Girardin
 */
object Codec {
    /** No compression. */
    const val UNCOMPRESSED = 0
    /** Snappy. */
    const val SNAPPY = 1
    /** Gzip (RFC 1952). */
    const val GZIP = 2
    /** LZO. */
    const val LZO = 3
    /** Brotli (RFC 7932). */
    const val BROTLI = 4
    /** LZ4 with the framing of Hadoop (deprecated: [LZ4_RAW]). */
    const val LZ4 = 5
    /** Zstandard (RFC 8878). */
    const val ZSTD = 6
    /** LZ4 blocks without framing. */
    const val LZ4_RAW = 7
}

/**
 * What a page holds: values, an index or a dictionary (`PageType`).
 *
 * @author Luc Girardin
 */
object PageType {
    /** Values, with their levels, in the first version of the format. */
    const val DATA_PAGE = 0
    /** An index, which no writer writes in this form. */
    const val INDEX_PAGE = 1
    /** The dictionary of the column chunk. */
    const val DICTIONARY_PAGE = 2
    /** Values, with their levels, in the second version of the format. */
    const val DATA_PAGE_V2 = 3
}

/**
 * The precision of a time or timestamp (`TimeUnit`).
 *
 * @author Luc Girardin
 */
enum class TimeUnit { MILLIS, MICROS, NANOS }

/**
 * `LogicalType`, the annotation of a column (a union in Thrift).
 *
 * @author Luc Girardin
 */
sealed class LogicalType {
    /** A text in UTF-8. */
    data object StringType : LogicalType()
    /** A group that is a map. */
    data object MapType : LogicalType()
    /** A group that is a list. */
    data object ListType : LogicalType()
    /** The name of a value of an enumeration. */
    data object EnumType : LogicalType()
    /** A decimal number of [precision] digits, [scale] of them after the point. */
    data class DecimalType(val scale: Int, val precision: Int) : LogicalType()
    /** A date, as the number of days from 1970-01-01. */
    data object DateType : LogicalType()
    /** A time of day in the [unit], in UTC or local. */
    data class TimeType(val isAdjustedToUTC: Boolean, val unit: TimeUnit) : LogicalType()
    /** A timestamp in the [unit] from 1970-01-01: an instant if it [isAdjustedToUTC], else a local date and time. */
    data class TimestampType(val isAdjustedToUTC: Boolean, val unit: TimeUnit) : LogicalType()
    /** An integer of [bitWidth] bits, signed or not. */
    data class IntType(val bitWidth: Int, val isSigned: Boolean) : LogicalType()
    /** A column with nothing but nulls. */
    data object UnknownType : LogicalType()
    /** A JSON text. */
    data object JsonType : LogicalType()
    /** A BSON document. */
    data object BsonType : LogicalType()
    /** A UUID, in 16 bytes. */
    data object UuidType : LogicalType()
    /** A floating-point number of 16 bits. */
    data object Float16Type : LogicalType()
    /** A value of any type (`VARIANT`), in the binary encoding of its own. */
    data object VariantType : LogicalType()
    /** A geometry in WKB with planar edges, in the coordinate reference system [crs]. */
    data class GeometryType(val crs: String?) : LogicalType()
    /** A geometry in WKB on the surface of the Earth, whose edges are interpolated by the [algorithm]. */
    data class GeographyType(val crs: String?, val algorithm: Int?) : LogicalType()
}

/**
 * An element of the schema: a column (with a [type]) or a group of [numChildren] elements that follow it.
 *
 * @author Luc Girardin
 */
data class SchemaElement(
    val name: String,
    val type: Int? = null,
    val typeLength: Int? = null,
    val repetition: Int? = null,
    val numChildren: Int? = null,
    val convertedType: Int? = null,
    val scale: Int? = null,
    val precision: Int? = null,
    val fieldId: Int? = null,
    val logicalType: LogicalType? = null,
)

/**
 * The statistics of a column chunk or page: the minimum and maximum as plain encoded values.
 *
 * @author Luc Girardin
 */
data class Statistics(
    val nullCount: Long? = null,
    val distinctCount: Long? = null,
    val minValue: ByteArray? = null,
    val maxValue: ByteArray? = null,
    /** The deprecated min and max, with the sort order of signed bytes. */
    val min: ByteArray? = null,
    val max: ByteArray? = null,
)

/**
 * An entry of the metadata of a file or of a column chunk (`KeyValue`).
 *
 * @author Luc Girardin
 */
data class KeyValue(val key: String, val value: String?)

/**
 * The extent of geometries (`BoundingBox`): the X and Y ranges, and the Z and M ranges when they have them.
 *
 * @author Luc Girardin
 */
data class BoundingBox(
    val xmin: Double,
    val xmax: Double,
    val ymin: Double,
    val ymax: Double,
    val zmin: Double? = null,
    val zmax: Double? = null,
    val mmin: Double? = null,
    val mmax: Double? = null,
)

/**
 * The statistics of a geometry column chunk (`GeospatialStatistics`): its bounding box, and the WKB codes of the types
 * of its geometries (1 Point to 7 GeometryCollection, plus 1000 with Z, 2000 with M, 3000 with both).
 *
 * @author Luc Girardin
 */
data class GeospatialStatistics(val bbox: BoundingBox?, val geospatialTypes: List<Int>?)

/**
 * The description of a column chunk (`ColumnMetaData`): its type, encodings and compression, its sizes, where its pages
 * start, and its statistics.
 *
 * @author Luc Girardin
 */
data class ColumnMetaData(
    val type: Int,
    val encodings: List<Int>,
    val pathInSchema: List<String>,
    val codec: Int,
    val numValues: Long,
    val totalUncompressedSize: Long,
    val totalCompressedSize: Long,
    val dataPageOffset: Long,
    val dictionaryPageOffset: Long? = null,
    val statistics: Statistics? = null,
    val keyValueMetadata: List<KeyValue>? = null,
    /** The bounding box and types of the geometries of a GEOMETRY or GEOGRAPHY column. */
    val geospatialStatistics: GeospatialStatistics? = null,
) {
    /** Where the chunk starts: its dictionary page, if any, comes first. */
    val startOffset: Long get() = dictionaryPageOffset?.takeIf { it in 1 until dataPageOffset } ?: dataPageOffset
}

/**
 * The values of a column in a row group (`ColumnChunk`): where they are, with their metadata and their page index.
 *
 * @author Luc Girardin
 */
data class ColumnChunk(
    val filePath: String? = null,
    val fileOffset: Long,
    val metaData: ColumnMetaData?,
    /** Where its [OffsetIndex] is, and its length, if the file has a page index. */
    val offsetIndexOffset: Long? = null,
    val offsetIndexLength: Int? = null,
    /** Where its [ColumnIndex] is, and its length, if the file has one for it. */
    val columnIndexOffset: Long? = null,
    val columnIndexLength: Int? = null,
)

/**
 * A data page of a column chunk (`PageLocation`): where it starts (its header), its size with it, and its first row.
 *
 * @author Luc Girardin
 */
data class PageLocation(val offset: Long, val compressedPageSize: Int, val firstRowIndex: Long)

/**
 * The locations of the data pages of a column chunk (`OffsetIndex`), part of the page index.
 *
 * @author Luc Girardin
 */
data class OffsetIndex(val pageLocations: List<PageLocation>)

/**
 * `BoundaryOrder`: whether the minimums and maximums of the pages of a [ColumnIndex] are sorted.
 *
 * @author Luc Girardin
 */
object BoundaryOrder {
    /** In no order. */
    const val UNORDERED = 0
    /** In ascending order. */
    const val ASCENDING = 1
    /** In descending order. */
    const val DESCENDING = 2
}

/**
 * The statistics of each data page of a column chunk (`ColumnIndex`), part of the page index: which pages hold only
 * nulls, the bounds of the values of the others (plain encoded; possibly looser than the values, e.g. truncated
 * strings), whether these are sorted ([BoundaryOrder]), and the number of nulls of each page.
 *
 * @author Luc Girardin
 */
class ColumnIndex(val nullPages: List<Boolean>, val minValues: List<ByteArray>, val maxValues: List<ByteArray>, val boundaryOrder: Int, val nullCounts: List<Long>?)

/**
 * A block of rows (`RowGroup`), with a chunk for each column.
 *
 * @author Luc Girardin
 */
data class RowGroup(val columns: List<ColumnChunk>, val totalByteSize: Long, val numRows: Long, val fileOffset: Long? = null, val totalCompressedSize: Long? = null, val ordinal: Int? = null)

/**
 * The footer of a file (`FileMetaData`): its schema, as the elements of a tree in depth-first order, its row groups and
 * its metadata.
 *
 * @author Luc Girardin
 */
data class FileMetaData(
    val version: Int,
    val schema: List<SchemaElement>,
    val numRows: Long,
    val rowGroups: List<RowGroup>,
    val keyValueMetadata: List<KeyValue>? = null,
    val createdBy: String? = null,
    /** Whether each column has the TYPE_ORDER column order (min and max values compared by their type). */
    val columnOrders: Int = 0,
) {
    /** The value of the footer key [key]. */
    fun metadata(key: String): String? = keyValueMetadata?.firstOrNull { it.key == key }?.value
}

/**
 * The header of a data page of version 1 (`DataPageHeader`).
 *
 * @author Luc Girardin
 */
data class DataPageHeader(val numValues: Int, val encoding: Int, val definitionLevelEncoding: Int, val repetitionLevelEncoding: Int)

/**
 * The header of a data page of version 2 (`DataPageHeaderV2`), whose levels are not compressed.
 *
 * @author Luc Girardin
 */
data class DataPageHeaderV2(
    val numValues: Int,
    val numNulls: Int,
    val numRows: Int,
    val encoding: Int,
    val definitionLevelsByteLength: Int,
    val repetitionLevelsByteLength: Int,
    val isCompressed: Boolean,
)

/**
 * The header of a dictionary page (`DictionaryPageHeader`).
 *
 * @author Luc Girardin
 */
data class DictionaryPageHeader(val numValues: Int, val encoding: Int)

/**
 * The header of a page (`PageHeader`): its type and sizes, with the header of that type.
 *
 * @author Luc Girardin
 */
data class PageHeader(
    val type: Int,
    val uncompressedPageSize: Int,
    val compressedPageSize: Int,
    val dataPageHeader: DataPageHeader? = null,
    val dictionaryPageHeader: DictionaryPageHeader? = null,
    val dataPageHeaderV2: DataPageHeaderV2? = null,
)

/**
 * Reads and writes the Thrift structures of parquet.thrift that the reader and writer use; the others are skipped.
 *
 * @author Luc Girardin
 */
internal object ParquetThrift {
    fun readFileMetaData(bytes: ByteArray, offset: Int = 0, end: Int = bytes.size): FileMetaData {
        val r = CompactReader(bytes, offset, end)
        var version = 0
        var schema: List<SchemaElement> = emptyList()
        var numRows = 0L
        var rowGroups: List<RowGroup> = emptyList()
        var keyValues: List<KeyValue>? = null
        var createdBy: String? = null
        var columnOrders = 0
        r.struct { id, type ->
            when (id) {
                1 -> version = r.i32()
                2 -> schema = r.list { readSchemaElement(r) }
                3 -> numRows = r.i64()
                4 -> rowGroups = r.list { readRowGroup(r) }
                5 -> keyValues = r.list { readKeyValue(r) }
                6 -> createdBy = r.string()
                7 -> columnOrders = r.list { r.skip(CompactType.STRUCT) }.size
                else -> r.skip(type)
            }
        }
        return FileMetaData(version, schema, numRows, rowGroups, keyValues, createdBy, columnOrders)
    }

    private fun readSchemaElement(r: CompactReader): SchemaElement {
        var name = ""
        var type: Int? = null
        var typeLength: Int? = null
        var repetition: Int? = null
        var numChildren: Int? = null
        var convertedType: Int? = null
        var scale: Int? = null
        var precision: Int? = null
        var fieldId: Int? = null
        var logicalType: LogicalType? = null
        r.struct { id, t ->
            when (id) {
                1 -> type = r.i32()
                2 -> typeLength = r.i32()
                3 -> repetition = r.i32()
                4 -> name = r.string()
                5 -> numChildren = r.i32()
                6 -> convertedType = r.i32()
                7 -> scale = r.i32()
                8 -> precision = r.i32()
                9 -> fieldId = r.i32()
                10 -> logicalType = readLogicalType(r)
                else -> r.skip(t)
            }
        }
        return SchemaElement(name, type, typeLength, repetition, numChildren, convertedType, scale, precision, fieldId, logicalType)
    }

    private fun readTimeUnit(r: CompactReader): TimeUnit {
        var unit = TimeUnit.MILLIS
        r.struct { id, t ->
            unit = when (id) {
                1 -> TimeUnit.MILLIS
                2 -> TimeUnit.MICROS
                3 -> TimeUnit.NANOS
                else -> unit
            }
            r.skip(t)
        }
        return unit
    }

    private fun readLogicalType(r: CompactReader): LogicalType? {
        var result: LogicalType? = null
        r.struct { id, t ->
            result = when (id) {
                1 -> LogicalType.StringType.also { r.skip(t) }
                2 -> LogicalType.MapType.also { r.skip(t) }
                3 -> LogicalType.ListType.also { r.skip(t) }
                4 -> LogicalType.EnumType.also { r.skip(t) }
                5 -> {
                    var scale = 0
                    var precision = 0
                    r.struct { fid, ft -> when (fid) { 1 -> scale = r.i32(); 2 -> precision = r.i32(); else -> r.skip(ft) } }
                    LogicalType.DecimalType(scale, precision)
                }
                6 -> LogicalType.DateType.also { r.skip(t) }
                7, 8 -> {
                    var utc = false
                    var unit = TimeUnit.MILLIS
                    r.struct { fid, ft -> when (fid) { 1 -> utc = r.bool(); 2 -> unit = readTimeUnit(r); else -> r.skip(ft) } }
                    if (id == 7) LogicalType.TimeType(utc, unit) else LogicalType.TimestampType(utc, unit)
                }
                10 -> {
                    var bitWidth = 32
                    var signed = true
                    r.struct { fid, ft -> when (fid) { 1 -> bitWidth = r.byte().toByte().toInt(); 2 -> signed = r.bool(); else -> r.skip(ft) } }
                    LogicalType.IntType(bitWidth, signed)
                }
                11 -> LogicalType.UnknownType.also { r.skip(t) }
                12 -> LogicalType.JsonType.also { r.skip(t) }
                13 -> LogicalType.BsonType.also { r.skip(t) }
                14 -> LogicalType.UuidType.also { r.skip(t) }
                15 -> LogicalType.Float16Type.also { r.skip(t) }
                16 -> LogicalType.VariantType.also { r.skip(t) }
                17 -> {
                    var crs: String? = null
                    r.struct { fid, ft -> if (fid == 1) crs = r.string() else r.skip(ft) }
                    LogicalType.GeometryType(crs)
                }
                18 -> {
                    var crs: String? = null
                    var algorithm: Int? = null
                    r.struct { fid, ft -> when (fid) { 1 -> crs = r.string(); 2 -> algorithm = r.i32(); else -> r.skip(ft) } }
                    LogicalType.GeographyType(crs, algorithm)
                }
                else -> { r.skip(t); result }
            }
        }
        return result
    }

    private fun readKeyValue(r: CompactReader): KeyValue {
        var key = ""
        var value: String? = null
        r.struct { id, t -> when (id) { 1 -> key = r.string(); 2 -> value = r.string(); else -> r.skip(t) } }
        return KeyValue(key, value)
    }

    private fun readRowGroup(r: CompactReader): RowGroup {
        var columns: List<ColumnChunk> = emptyList()
        var totalByteSize = 0L
        var numRows = 0L
        var fileOffset: Long? = null
        var totalCompressedSize: Long? = null
        var ordinal: Int? = null
        r.struct { id, t ->
            when (id) {
                1 -> columns = r.list { readColumnChunk(r) }
                2 -> totalByteSize = r.i64()
                3 -> numRows = r.i64()
                5 -> fileOffset = r.i64()
                6 -> totalCompressedSize = r.i64()
                7 -> ordinal = r.i32()
                else -> r.skip(t)
            }
        }
        return RowGroup(columns, totalByteSize, numRows, fileOffset, totalCompressedSize, ordinal)
    }

    private fun readColumnChunk(r: CompactReader): ColumnChunk {
        var filePath: String? = null
        var fileOffset = 0L
        var metaData: ColumnMetaData? = null
        var offsetIndexOffset: Long? = null
        var offsetIndexLength: Int? = null
        var columnIndexOffset: Long? = null
        var columnIndexLength: Int? = null
        r.struct { id, t ->
            when (id) {
                1 -> filePath = r.string()
                2 -> fileOffset = r.i64()
                3 -> metaData = readColumnMetaData(r)
                4 -> offsetIndexOffset = r.i64()
                5 -> offsetIndexLength = r.i32()
                6 -> columnIndexOffset = r.i64()
                7 -> columnIndexLength = r.i32()
                else -> r.skip(t)
            }
        }
        return ColumnChunk(filePath, fileOffset, metaData, offsetIndexOffset, offsetIndexLength, columnIndexOffset, columnIndexLength)
    }

    private fun readColumnMetaData(r: CompactReader): ColumnMetaData {
        var type = 0
        var encodings: List<Int> = emptyList()
        var path: List<String> = emptyList()
        var codec = 0
        var numValues = 0L
        var uncompressed = 0L
        var compressed = 0L
        var keyValues: List<KeyValue>? = null
        var dataPageOffset = 0L
        var dictionaryPageOffset: Long? = null
        var statistics: Statistics? = null
        var geospatial: GeospatialStatistics? = null
        r.struct { id, t ->
            when (id) {
                1 -> type = r.i32()
                2 -> encodings = r.list { r.i32() }
                3 -> path = r.list { r.string() }
                4 -> codec = r.i32()
                5 -> numValues = r.i64()
                6 -> uncompressed = r.i64()
                7 -> compressed = r.i64()
                8 -> keyValues = r.list { readKeyValue(r) }
                9 -> dataPageOffset = r.i64()
                11 -> dictionaryPageOffset = r.i64()
                12 -> statistics = readStatistics(r)
                // Read leniently: a box whose fields are not doubles (as some writers write them) is left out
                17 -> geospatial = runCatching { readGeospatialStatistics(r) }.getOrNull()
                else -> r.skip(t)
            }
        }
        return ColumnMetaData(type, encodings, path, codec, numValues, uncompressed, compressed, dataPageOffset, dictionaryPageOffset, statistics, keyValues, geospatial)
    }

    private fun readGeospatialStatistics(r: CompactReader): GeospatialStatistics {
        var bbox: BoundingBox? = null
        var types: List<Int>? = null
        r.struct { id, t ->
            when (id) {
                1 -> {
                    val fields = arrayOfNulls<Double>(8)
                    r.struct { fid, ft ->
                        if (fid in 1..8 && ft == CompactType.DOUBLE) fields[fid - 1] = r.double() else r.skip(ft)
                    }
                    val (xmin, xmax, ymin, ymax) = fields
                    if (xmin != null && xmax != null && ymin != null && ymax != null) {
                        bbox = BoundingBox(xmin, xmax, ymin, ymax, fields[4], fields[5], fields[6], fields[7])
                    }
                }
                2 -> types = r.list { r.i32() }
                else -> r.skip(t)
            }
        }
        return GeospatialStatistics(bbox, types)
    }

    private fun readStatistics(r: CompactReader): Statistics {
        var max: ByteArray? = null
        var min: ByteArray? = null
        var nullCount: Long? = null
        var distinctCount: Long? = null
        var maxValue: ByteArray? = null
        var minValue: ByteArray? = null
        r.struct { id, t ->
            when (id) {
                1 -> max = r.binary()
                2 -> min = r.binary()
                3 -> nullCount = r.i64()
                4 -> distinctCount = r.i64()
                5 -> maxValue = r.binary()
                6 -> minValue = r.binary()
                else -> r.skip(t)
            }
        }
        return Statistics(nullCount, distinctCount, minValue, maxValue, min, max)
    }

    /** Reads a page header at the reader's position. */
    fun readPageHeader(r: CompactReader): PageHeader {
        var type = 0
        var uncompressed = 0
        var compressed = 0
        var data: DataPageHeader? = null
        var dictionary: DictionaryPageHeader? = null
        var dataV2: DataPageHeaderV2? = null
        r.struct { id, t ->
            when (id) {
                1 -> type = r.i32()
                2 -> uncompressed = r.i32()
                3 -> compressed = r.i32()
                5 -> {
                    var numValues = 0
                    var encoding = 0
                    var definition = 0
                    var repetition = 0
                    r.struct { fid, ft ->
                        when (fid) {
                            1 -> numValues = r.i32()
                            2 -> encoding = r.i32()
                            3 -> definition = r.i32()
                            4 -> repetition = r.i32()
                            else -> r.skip(ft)
                        }
                    }
                    data = DataPageHeader(numValues, encoding, definition, repetition)
                }
                7 -> {
                    var numValues = 0
                    var encoding = 0
                    r.struct { fid, ft -> when (fid) { 1 -> numValues = r.i32(); 2 -> encoding = r.i32(); else -> r.skip(ft) } }
                    dictionary = DictionaryPageHeader(numValues, encoding)
                }
                8 -> {
                    var numValues = 0
                    var numNulls = 0
                    var numRows = 0
                    var encoding = 0
                    var definitionLength = 0
                    var repetitionLength = 0
                    var isCompressed = true
                    r.struct { fid, ft ->
                        when (fid) {
                            1 -> numValues = r.i32()
                            2 -> numNulls = r.i32()
                            3 -> numRows = r.i32()
                            4 -> encoding = r.i32()
                            5 -> definitionLength = r.i32()
                            6 -> repetitionLength = r.i32()
                            7 -> isCompressed = r.bool()
                            else -> r.skip(ft)
                        }
                    }
                    dataV2 = DataPageHeaderV2(numValues, numNulls, numRows, encoding, definitionLength, repetitionLength, isCompressed)
                }
                else -> r.skip(t)
            }
        }
        return PageHeader(type, uncompressed, compressed, data, dictionary, dataV2)
    }

    fun writeFileMetaData(m: FileMetaData): ByteArray {
        val w = CompactWriter()
        w.structBegin()
        w.i32(1, m.version)
        w.structList(2, m.schema) { writeSchemaElement(this, it) }
        w.i64(3, m.numRows)
        w.structList(4, m.rowGroups) { writeRowGroup(this, it) }
        m.keyValueMetadata?.let { kvs -> w.structList(5, kvs) { writeKeyValue(this, it) } }
        m.createdBy?.let { w.string(6, it) }
        // TYPE_ORDER for every column: the min and max values are compared by the logical type
        if (m.columnOrders > 0) w.structList(7, List(m.columnOrders) { it }) { struct(1) {} }
        w.structEnd()
        return w.toByteArray()
    }

    private fun writeSchemaElement(w: CompactWriter, e: SchemaElement) {
        e.type?.let { w.i32(1, it) }
        e.typeLength?.let { w.i32(2, it) }
        e.repetition?.let { w.i32(3, it) }
        w.string(4, e.name)
        e.numChildren?.let { w.i32(5, it) }
        e.convertedType?.let { w.i32(6, it) }
        e.scale?.let { w.i32(7, it) }
        e.precision?.let { w.i32(8, it) }
        e.fieldId?.let { w.i32(9, it) }
        e.logicalType?.let { logical -> w.struct(10) { writeLogicalType(this, logical) } }
    }

    private fun writeTimeUnit(w: CompactWriter, id: Int, unit: TimeUnit) = w.struct(id) {
        struct(when (unit) { TimeUnit.MILLIS -> 1; TimeUnit.MICROS -> 2; TimeUnit.NANOS -> 3 }) {}
    }

    private fun writeLogicalType(w: CompactWriter, t: LogicalType) {
        when (t) {
            LogicalType.StringType -> w.struct(1) {}
            LogicalType.MapType -> w.struct(2) {}
            LogicalType.ListType -> w.struct(3) {}
            LogicalType.EnumType -> w.struct(4) {}
            is LogicalType.DecimalType -> w.struct(5) { i32(1, t.scale); i32(2, t.precision) }
            LogicalType.DateType -> w.struct(6) {}
            is LogicalType.TimeType -> w.struct(7) { bool(1, t.isAdjustedToUTC); writeTimeUnit(this, 2, t.unit) }
            is LogicalType.TimestampType -> w.struct(8) { bool(1, t.isAdjustedToUTC); writeTimeUnit(this, 2, t.unit) }
            is LogicalType.IntType -> w.struct(10) { byte(1, t.bitWidth); bool(2, t.isSigned) }
            LogicalType.UnknownType -> w.struct(11) {}
            LogicalType.JsonType -> w.struct(12) {}
            LogicalType.BsonType -> w.struct(13) {}
            LogicalType.UuidType -> w.struct(14) {}
            LogicalType.Float16Type -> w.struct(15) {}
            LogicalType.VariantType -> w.struct(16) {}
            is LogicalType.GeometryType -> w.struct(17) { t.crs?.let { string(1, it) } }
            is LogicalType.GeographyType -> w.struct(18) { t.crs?.let { string(1, it) }; t.algorithm?.let { i32(2, it) } }
        }
    }

    private fun writeKeyValue(w: CompactWriter, kv: KeyValue) {
        w.string(1, kv.key)
        kv.value?.let { w.string(2, it) }
    }

    private fun writeRowGroup(w: CompactWriter, g: RowGroup) {
        w.structList(1, g.columns) { writeColumnChunk(this, it) }
        w.i64(2, g.totalByteSize)
        w.i64(3, g.numRows)
        g.fileOffset?.let { w.i64(5, it) }
        g.totalCompressedSize?.let { w.i64(6, it) }
        g.ordinal?.let { w.fieldHeaderPublic(7, CompactType.I16); w.i32Value(it) }
    }

    private fun writeColumnChunk(w: CompactWriter, c: ColumnChunk) {
        c.filePath?.let { w.string(1, it) }
        w.i64(2, c.fileOffset)
        c.metaData?.let { m -> w.struct(3) { writeColumnMetaData(this, m) } }
        c.offsetIndexOffset?.let { w.i64(4, it) }
        c.offsetIndexLength?.let { w.i32(5, it) }
        c.columnIndexOffset?.let { w.i64(6, it) }
        c.columnIndexLength?.let { w.i32(7, it) }
    }

    fun writeOffsetIndex(index: OffsetIndex): ByteArray {
        val w = CompactWriter()
        w.structBegin()
        w.structList(1, index.pageLocations) { i64(1, it.offset); i32(2, it.compressedPageSize); i64(3, it.firstRowIndex) }
        w.structEnd()
        return w.toByteArray()
    }

    fun writeColumnIndex(index: ColumnIndex): ByteArray {
        val w = CompactWriter()
        w.structBegin()
        w.boolList(1, index.nullPages)
        w.binaryList(2, index.minValues)
        w.binaryList(3, index.maxValues)
        w.i32(4, index.boundaryOrder)
        index.nullCounts?.let { w.i64List(5, it) }
        w.structEnd()
        return w.toByteArray()
    }

    fun readOffsetIndex(bytes: ByteArray): OffsetIndex {
        val r = CompactReader(bytes)
        var locations: List<PageLocation> = emptyList()
        r.struct { id, t ->
            if (id == 1) {
                locations = r.list {
                    var offset = 0L
                    var size = 0
                    var first = 0L
                    r.struct { fid, ft -> when (fid) { 1 -> offset = r.i64(); 2 -> size = r.i32(); 3 -> first = r.i64(); else -> r.skip(ft) } }
                    PageLocation(offset, size, first)
                }
            } else {
                r.skip(t)
            }
        }
        return OffsetIndex(locations)
    }

    fun readColumnIndex(bytes: ByteArray): ColumnIndex {
        val r = CompactReader(bytes)
        var nullPages: List<Boolean> = emptyList()
        var mins: List<ByteArray> = emptyList()
        var maxs: List<ByteArray> = emptyList()
        var order = BoundaryOrder.UNORDERED
        var nullCounts: List<Long>? = null
        r.struct { id, t ->
            when (id) {
                1 -> nullPages = r.list { r.bool(inField = false) }
                2 -> mins = r.list { r.binary() }
                3 -> maxs = r.list { r.binary() }
                4 -> order = r.i32()
                5 -> nullCounts = r.list { r.i64() }
                else -> r.skip(t)
            }
        }
        return ColumnIndex(nullPages, mins, maxs, order, nullCounts)
    }

    private fun writeColumnMetaData(w: CompactWriter, m: ColumnMetaData) {
        w.i32(1, m.type)
        w.i32List(2, m.encodings)
        w.stringList(3, m.pathInSchema)
        w.i32(4, m.codec)
        w.i64(5, m.numValues)
        w.i64(6, m.totalUncompressedSize)
        w.i64(7, m.totalCompressedSize)
        m.keyValueMetadata?.let { kvs -> w.structList(8, kvs) { writeKeyValue(this, it) } }
        w.i64(9, m.dataPageOffset)
        m.dictionaryPageOffset?.let { w.i64(11, it) }
        m.statistics?.let { s -> w.struct(12) { writeStatistics(this, s) } }
        m.geospatialStatistics?.let { g ->
            w.struct(17) {
                g.bbox?.let { b ->
                    struct(1) {
                        // Doubles, as the box requires (whole numbers too)
                        double(1, b.xmin); double(2, b.xmax); double(3, b.ymin); double(4, b.ymax)
                        b.zmin?.let { double(5, it) }; b.zmax?.let { double(6, it) }
                        b.mmin?.let { double(7, it) }; b.mmax?.let { double(8, it) }
                    }
                }
                g.geospatialTypes?.let { i32List(2, it) }
            }
        }
    }

    private fun writeStatistics(w: CompactWriter, s: Statistics) {
        s.max?.let { w.binary(1, it) }
        s.min?.let { w.binary(2, it) }
        s.nullCount?.let { w.i64(3, it) }
        s.distinctCount?.let { w.i64(4, it) }
        s.maxValue?.let { w.binary(5, it) }
        s.minValue?.let { w.binary(6, it) }
    }

    fun writePageHeader(h: PageHeader): ByteArray {
        val w = CompactWriter(org.molap.io.ByteBuilder(64))
        w.structBegin()
        w.i32(1, h.type)
        w.i32(2, h.uncompressedPageSize)
        w.i32(3, h.compressedPageSize)
        h.dataPageHeader?.let { d ->
            w.struct(5) { i32(1, d.numValues); i32(2, d.encoding); i32(3, d.definitionLevelEncoding); i32(4, d.repetitionLevelEncoding) }
        }
        h.dictionaryPageHeader?.let { d -> w.struct(7) { i32(1, d.numValues); i32(2, d.encoding) } }
        h.dataPageHeaderV2?.let { d ->
            w.struct(8) {
                i32(1, d.numValues); i32(2, d.numNulls); i32(3, d.numRows); i32(4, d.encoding)
                i32(5, d.definitionLevelsByteLength); i32(6, d.repetitionLevelsByteLength); bool(7, d.isCompressed)
            }
        }
        w.structEnd()
        return w.toByteArray()
    }
}
