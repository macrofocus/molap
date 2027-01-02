/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.RandomAccessSink
import org.molap.io.RandomAccessSource
import org.molap.io.readRanges
import org.molap.io.runNow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.macrofocus.kts.geom.Geometry
import org.molap.dataframe.AbstractMutableDataFrame
import org.molap.dataframe.BooleanColumn
import org.molap.dataframe.ColumnSlice
import org.molap.dataframe.ColumnarDataFrame
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.NullMask
import org.molap.dataframe.ObjectColumn
import org.molap.dataframe.SlicedDataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.columnSlice
import org.molap.dataframe.inBlocks
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.ReMappedDataFrame
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.concurrent.Volatile
import kotlin.reflect.KClass

/**
 * The footer keys written with the tables of the data frames.
 *
 * @author Luc Girardin
 */
object ParquetKeys {
    /** The types of the columns (column name to [StoredType.name]), and the declared classes that differ from them. */
    const val COLUMNS = "macrofocus.columns"

    /** The GeoParquet metadata of the geometry columns. */
    const val GEO = "geo"
}

/**
 * A data frame on a Parquet file, whose columns are read when first used: the names and types of the columns and the
 * number of rows come from the footer, read by [open], and a column's pages are read and decoded the first time one of
 * its values is asked for.
 *
 * From a [synchronous][RandomAccessSource.isSynchronous] source (a file on the JVM, an array), a column is read at once
 * by [getValueAt]. From another (HTTP with range requests, a Blob of the browser), the columns must be [loaded][load]
 * first: until then their values are null, and a column asked for is loaded in [scope], if given. The columns asked for
 * before they were read are then announced to the listeners by a [DataFrameEvent], once, when they are read: by that
 * load, or by a load in the background ([loadInBackground]) of the columns not needed at once.
 *
 * Whether a column has arrived is told by [isAvailable]. From an asynchronous source, the columns are decoded on
 * [Dispatchers.Default], and announced in the context of the code that loads them ([scope] for those read in the
 * background): a scope of the thread of the user interface has its views told there.
 *
 * Values can be changed ([setValueAt]): the column is then held as values in memory.
 *
 * @author Luc Girardin
 */
class ParquetDataFrame private constructor(
    val file: ParquetFile,
    private val types: List<StoredType>,
    private val classes: List<KClass<*>>,
    private val scope: CoroutineScope?,
    /** The row groups of the file read, in their order (null: all); the others are skipped. */
    val rowGroups: List<Int>? = null,
    /**
     * The geometry columns of the file (GeoParquet), by name, with their coordinate reference systems: the geometries of
     * those in another coordinate system than the longitudes and latitudes of WGS84 are converted to these when read
     * (when it is one of [org.molap.geometry.CoordinateSystem]), as those of a Shapefile with its .prj.
     */
    val geometryColumns: Map<String, GeoParquetColumn> = emptyMap(),
) : AbstractMutableDataFrame<Int, String, Any?>(), ColumnarDataFrame<String>, SlicedDataFrame<String>, AutoCloseable {
    private val rows = file.rowCount(rowGroups).toInt()

    override val rowIndex: UniqueIndex<Int> = IntegerRangeUniqueIndex(0, rows - 1)

    override val columnIndex: UniqueIndex<String> = DefaultUniqueIndex(*Array(file.columns.size) { file.columns[it].name })

    private class Column(val parquet: ParquetColumn, val type: StoredType) {
        /** The physical values of a column whose values are the physical ones. */
        @Volatile
        var values: ColumnValues? = null

        /** The values of the other columns, and of the changed ones. */
        @Volatile
        var objects: Array<Any?>? = null

        @Volatile
        var loading = false

        /** The values as a column of a column store ([columnSlice]), made once, until a value is changed. */
        @Volatile
        var dataColumn: DataColumn<*>? = null

        /** Whether its values were asked for before it was read, and given as null: to announce once read. */
        @Volatile
        var requested = false

        /** When it was asked for ([requests] then), for those asked for first to be read first. */
        var requestedAt = 0L

        val isLoaded: Boolean get() = values != null || objects != null
    }

    /** The columns asked for so far, numbering them in [Column.requestedAt]. */
    private var requests = 0L

    private val columns = Array(file.columns.size) { Column(file.columns[it], types[it]) }

    override val rowCount: Int get() = rows

    override val columnCount: Int get() = columns.size

    override fun getRowClass(row: Int): KClass<*> = Any::class

    override fun getColumnClass(column: String): KClass<*> = classes[columnIndex.getAddress(column)]

    /** The type in which the values of [column] are stored. */
    fun getStoredType(column: String): StoredType = types[columnIndex.getAddress(column)]

    /** Whether the values of [column] have been read. */
    fun isLoaded(column: String): Boolean = columns[columnIndex.getAddress(column)].isLoaded

    /**
     * Whether the values of [column] are there: always from a synchronous source (where a column is read when first
     * used), else once read. A column not read yet is marked asked for, announced once read, and starts being read in
     * [scope] unless it is already.
     */
    override fun isAvailable(column: String): Boolean {
        val c = columns[columnIndex.getAddress(column)]
        return c.isLoaded || file.source.isSynchronous || loadNow(c)
    }

    /**
     * Whether [column] holds a single value (missing values aside), from the statistics of the footer, without reading
     * it: false for a column of missing values only; null when they do not tell (no statistics, or values of other types
     * than numbers, dates and texts).
     */
    fun isConstant(column: String): Boolean? {
        val c = columns[columnIndex.getAddress(column)].parquet
        if (c.isList) return null
        var min: Comparable<*>? = null
        var max: Comparable<*>? = null
        for (g in rowGroups ?: file.metadata.rowGroups.indices.toList()) {
            val meta = file.metadata.rowGroups[g].columns[c.leafIndex].metaData ?: return null
            val bounds = file.bounds(c, g)
            if (bounds == null) {
                // A row group of missing values only, or without statistics
                if (meta.statistics?.nullCount == meta.numValues) continue else return null
            }
            if (min == null) {
                min = bounds.first
                max = bounds.second
            } else if (min != bounds.first || max != bounds.second) {
                return false
            }
        }
        return min != null && min == max
    }

    /** The columns not read yet. */
    val unavailableColumns: List<String> get() = columns.filter { !it.isLoaded }.map { it.parquet.name }

    override fun getValueAt(row: Int, column: String): Any? {
        val c = columns[columnIndex.getAddress(column)]
        c.objects?.let { return it[row] }
        val values = c.values ?: run {
            if (!loadNow(c)) return null
            c.objects?.let { return it[row] }
            c.values ?: return null
        }
        return value(c, values, row)
    }

    /**
     * The values of a column read at once, read first if needed from a synchronous source. From another, a column not
     * read yet throws [IllegalStateException]: its values would be written as missing (a document saved while its
     * columns are still read in the background).
     */
    override fun readColumn(column: String, from: Int, to: Int, into: Array<Any?>): Boolean {
        val c = columns[columnIndex.getAddress(column)]
        if (!c.isLoaded && !loadNow(c)) throw IllegalStateException("The column $column is still being read")
        c.objects?.let { it.copyInto(into, 0, from, to); return true }
        val values = c.values ?: return false
        for (r in from until to) into[r - from] = value(c, values, r)
        return true
    }

    /**
     * The physical values of [column] at the rows [from] until [to], if they are held as such (a column of a type
     * whose values are the physical ones, unchanged): written again without being converted.
     */
    internal fun physicalValues(column: String, from: Int, to: Int): ColumnValues? {
        val c = columns[columnIndex.getAddress(column)]
        if (c.objects != null || c.type.isList || !c.type.isIdentity) return null
        if (c.values == null && !loadNow(c)) return null
        val v = c.values ?: return null
        val present = v.present?.copyOfRange(from, to)?.takeIf { p -> !p.all { it } }
        return ColumnValues(
            v.kind, to - from, present,
            booleans = v.booleans?.copyOfRange(from, to), ints = v.ints?.copyOfRange(from, to), longs = v.longs?.copyOfRange(from, to),
            floats = v.floats?.copyOfRange(from, to), doubles = v.doubles?.copyOfRange(from, to), objects = v.objects?.copyOfRange(from, to),
            codes = v.codes?.copyOfRange(from, to), dictionary = v.dictionary,
        )
    }

    /** The value of row [row] of the physical [values]. */
    private fun value(c: Column, values: ColumnValues, row: Int): Any? {
        if (!values.isPresent(row)) return null
        return when (values.kind) {
            ValueKind.DOUBLE -> values.doubles!![row]
            ValueKind.INT -> values.ints!![row]
            ValueKind.LONG -> values.longs!![row]
            ValueKind.FLOAT -> values.floats!![row]
            ValueKind.BOOLEAN -> values.booleans!![row]
            ValueKind.STRING, ValueKind.BINARY -> values.objectAt(row)
        }.let { if (c.type.isIdentity || it == null) it else c.type.load(it) }
    }

    /**
     * The values of the [column] as a column of a column store, read first if needed from a synchronous source (null
     * from another until read, and for the lists): the numbers of the file held as they were decoded (no copy), the
     * strings in a dictionary (that of the file, when it has one), the other types converted once. Kept until a value of
     * the column is changed.
     */
    override fun columnSlice(column: String): ColumnSlice? {
        val address = columnIndex.getAddress(column)
        if (address < 0) return null
        val c = columns[address]
        c.dataColumn?.let { return ColumnSlice(it, null) }
        if (c.type.isList) return null
        if (!c.isLoaded && !loadNow(c)) return null
        val values = c.values
        val mask = values?.present?.let { present -> NullMask.of(rows) { !present[it] } }
        val data: DataColumn<*> = when {
            c.objects == null && values != null && c.type.isIdentity && values.kind == ValueKind.DOUBLE -> DoubleColumn(values.doubles!!, mask)
            c.objects == null && values != null && c.type.isIdentity && values.kind == ValueKind.INT -> IntColumn(values.ints!!, mask)
            c.objects == null && values != null && c.type.isIdentity && values.kind == ValueKind.LONG -> LongColumn(values.longs!!, mask)
            c.objects == null && values != null && c.type.isIdentity && values.kind == ValueKind.BOOLEAN -> BooleanColumn(values.booleans!!, mask)
            c.objects == null && values?.codes != null && classes[address] == String::class -> DictionaryColumn(values.codes, values.dictionary!!, String::class)
            c.objects == null && values?.isMostlyDistinct == true && classes[address] == String::class -> ObjectColumn<Any?>(values.objects!!, String::class)
            else -> {
                val type = classes[address]
                val builder = DataColumnBuilder(type, rows, lenient = true)
                val objects = c.objects
                for (r in 0 until rows) builder.add(if (objects != null) objects[r] else values?.let { value(c, it, r) })
                builder.build()
            }
        }
        if (data.type != classes[address] && data !is ObjectColumn<*>) return null
        c.dataColumn = data
        return ColumnSlice(data, null)
    }

    /**
     * Changes a value, the column read first if needed from a synchronous source. From another, a column not read yet
     * throws [IllegalStateException], as [readColumn] does: its other values would be lost, the column filled with
     * missing values and taken as read.
     */
    override fun setValueAt(row: Int, column: String, value: Any?) {
        val c = columns[columnIndex.getAddress(column)]
        if (!c.isLoaded && !loadNow(c)) throw IllegalStateException("The column $column is still being read")
        c.dataColumn = null
        if (c.objects == null) {
            val values = c.values
            if (c.objects == null) c.objects = Array(rows) { r -> values?.let { value(c, it, r) } }
            c.values = null
        }
        c.objects!![row] = value
        notifyDataFrameChanged(DataFrameEvent(listOf(row), listOf(column), false))
    }

    /**
     * Reads [c] now if the source is synchronous; or else marks it asked for and, unless it is being read already,
     * starts reading it in [scope]. Whether it was read.
     */
    private fun loadNow(c: Column): Boolean {
        if (file.source.isSynchronous) {
            runNow { load(listOf(c), announce = false) }
            return true
        }
        if (!c.requested) {
            c.requestedAt = requests++
            c.requested = true
        }
        if (scope != null && !c.loading) {
            c.loading = true
            scope.launch { load(listOf(c), announce = true) }
        }
        return false
    }

    /**
     * Reads the [columns] not read yet (all by default), with as few reads as possible: the chunks of the columns are
     * merged when they are close, as they are within a row group. The columns asked for before (whose values were given
     * as null) are announced to the listeners once read.
     */
    suspend fun load(columns: Collection<String> = columnIndex.keys().toList(), waitForBackground: Boolean = true) {
        val wanted = columns.map { this.columns[columnIndex.getAddress(it)] }
        // Those being read in the background are waited for, not read again (unless that cannot be: a caller blocking
        // the thread on which the background reading announces its columns)
        if (waitForBackground && wanted.any { it.loading }) background?.join()
        load(wanted, announce = true, force = !waitForBackground)
    }

    /** The reading in the background of the columns not needed at once ([loadInBackground]), while it lasts. */
    @Volatile
    private var background: Job? = null

    /**
     * Reads the [columns] not read yet (all by default) in [scope], in the background, those not being read already:
     * in batches of about [batchBytes] (compressed), each announcing the columns of it asked for meanwhile once read,
     * those asked for first (a column a view shows before it arrived). Null without a scope.
     */
    fun loadInBackground(columns: Collection<String> = columnIndex.keys().toList(), batchBytes: Long = BATCH_BYTES): Job? {
        val wanted = columns.map { this.columns[columnIndex.getAddress(it)] }.filter { !it.isLoaded && !it.loading }
        if (scope == null || wanted.isEmpty()) return null
        wanted.forEach { it.loading = true }
        return scope.launch {
            val remaining = wanted.toMutableList()
            try {
                while (remaining.isNotEmpty()) {
                    // Those asked for first, then in their order
                    remaining.sortWith(compareBy({ if (it.requested) 0 else 1 }, { if (it.requested) it.requestedAt else 0L }))
                    var bytes = 0L
                    var n = 0
                    while (n < remaining.size && (n == 0 || bytes + chunkBytes(remaining[n]) <= batchBytes)) bytes += chunkBytes(remaining[n++])
                    val batch = remaining.subList(0, n).toList()
                    remaining.subList(0, n).clear()
                    load(batch, announce = true)
                }
            } finally {
                remaining.forEach { it.loading = false }
            }
        }.also { background = it }
    }

    /** The compressed size of the chunks of [c]. */
    private fun chunkBytes(c: Column): Long = file.chunkRanges(c.parquet, rowGroups).sumOf { it.second.toLong() }

    private suspend fun load(columns: List<Column>, announce: Boolean, force: Boolean = false) {
        val needed = columns.filter { !it.isLoaded }
        if (needed.isEmpty()) return
        // Being read elsewhere: left as they are (unless read here too, forced), so that they still read the others
        val reading = if (force) needed.filter { it.loading } else emptyList()
        needed.forEach { it.loading = true }
        try {
            // From an asynchronous source, decoded away from the thread of the caller (that of the user interface)
            if (file.source.isSynchronous) read(needed) else withContext(Dispatchers.Default) { read(needed) }
        } finally {
            needed.forEach { if (it !in reading) it.loading = false }
        }
        if (announce) {
            val asked = needed.filter { it.requested }
            if (asked.isNotEmpty()) {
                asked.forEach { it.requested = false }
                notifyDataFrameChanged(DataFrameEvent(null, asked.map { it.parquet.name }, false))
            }
        }
    }

    /** Reads and decodes the [needed] columns. */
    private suspend fun read(needed: List<Column>) {
            val ranges = needed.map { file.chunkRanges(it.parquet, rowGroups) }
            val chunks = file.source.readRanges(ranges.flatten())
            val first = IntArray(needed.size)
            for (k in 1 until needed.size) first[k] = first[k - 1] + ranges[k - 1].size
            // The columns decoded in parallel (on the JVM), as are the pages of each
            val decoded = parallelMap(needed.indices.toList()) { k ->
                // The strings as codes of the dictionary of the file, for columnSlice
                file.decode(needed[k].parquet, chunks.subList(first[k], first[k] + ranges[k].size), rowGroups, coded = needed[k].type.isIdentity && !needed[k].type.isList)
            }
            for ((k, c) in needed.withIndex()) {
                val values = decoded[k]
                if (c.isLoaded) continue
                if (c.type.isIdentity && !c.type.isList) {
                    c.values = values
                } else {
                    c.objects = convert(c.type, values)
                }
            }
    }

    /** The values of a column of a type whose values are not the physical ones, or of a list. */
    private fun convert(type: StoredType, values: ColumnValues): Array<Any?> {
        fun raw(i: Int): Any = when (values.kind) {
            ValueKind.DOUBLE -> values.doubles!![i]
            ValueKind.INT -> values.ints!![i]
            ValueKind.LONG -> values.longs!![i]
            ValueKind.FLOAT -> values.floats!![i]
            ValueKind.BOOLEAN -> values.booleans!![i]
            ValueKind.STRING, ValueKind.BINARY -> values.objects!![i]!!
        }
        val element = type.element
        return if (element == null) {
            Array(rows) { r -> if (values.isPresent(r)) type.load(raw(r)) else null }
        } else {
            val offsets = values.offsets!!
            Array(rows) { r ->
                if (!values.isPresent(r)) {
                    null
                } else {
                    type.list((offsets[r] until offsets[r + 1]).map { e ->
                        if (values.elementPresent == null || values.elementPresent[e]) element.load(raw(e)) else null
                    })
                }
            }
        }
    }

    /** Closes the file (its source). */
    override fun close() = file.close()

    companion object {
        /** The size of the batches of columns read in the background: one range request, or a few, each. */
        const val BATCH_BYTES = 2L shl 20

        /** Opens the Parquet file in [source] as a data frame, reading its footer only. */
        suspend fun open(source: RandomAccessSource, scope: CoroutineScope? = null): ParquetDataFrame = of(ParquetFile.open(source), scope)

        /**
         * The data frame of an opened Parquet [file]: of all its rows, or only of the row groups [rowGroups] (chosen by
         * [ParquetFile.rowGroupsOverlapping] or [ParquetFile.rowGroupsContaining]), the others never read.
         */
        fun of(file: ParquetFile, scope: CoroutineScope? = null, rowGroups: List<Int>? = null): ParquetDataFrame {
            val annotations = file.metadata(ParquetKeys.COLUMNS)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
            val stored = annotations?.get("types")?.let { it as? JsonObject }
            val declared = annotations?.get("classes")?.let { it as? JsonObject }
            val geometryColumns = GeoParquet.columns(file)
            val types = file.columns.map { column ->
                val geometry = geometryColumns[column.name]
                val inferred = StoredType.of(column, geometry != null)
                // The type written by molap, if its storage is that of the column: for a timestamp, in the same unit too
                // (molap wrote instants and date-times in milliseconds before version 2026.0.18, in microseconds since)
                val named = stored?.get(column.name)?.jsonPrimitive?.content?.let { StoredType.named(it) }
                fun unit(t: StoredType) = ((t.element ?: t).logicalType as? LogicalType.TimestampType)?.unit
                val type = named?.takeIf { it.physicalType == inferred.physicalType && it.isList == inferred.isList && unit(it) == unit(inferred) } ?: inferred
                // Geometries in another coordinate system, converted to longitudes and latitudes as they are read
                val conversion = geometry?.conversion
                if (conversion != null && !type.isList && StoredType.isGeometry(type.kClass)) StoredType.geometry(type.kClass, conversion) else type
            }
            val classes = file.columns.mapIndexed { i, column ->
                when (declared?.get(column.name)?.jsonPrimitive?.content) {
                    "Any" -> Any::class
                    else -> types[i].kClass
                }
            }
            return ParquetDataFrame(file, types, classes, scope, rowGroups, geometryColumns)
        }
    }
}

/**
 * Writes [this] as a Parquet file to [sink]: the type of each column from its class (or its values, for the columns of
 * any class), written in the footer under [ParquetKeys.COLUMNS] with [metadata]; row groups of about [rowGroupSize]
 * bytes before compression.
 */
fun DataFrame<*, *, *>.writeParquet(
    sink: RandomAccessSink,
    options: ParquetOptions = ParquetOptions(),
    metadata: Map<String, String> = emptyMap(),
    rowGroupSize: Long = 128L shl 20,
) {
    @Suppress("UNCHECKED_CAST")
    val frame = this as DataFrame<Any?, Any?, Any?>
    val keys = (0 until frame.columnCount).map { frame.getColumnKey(it) }
    // The row keys read when needed (the values of a column store or of its views are read without them)
    val rowCount = frame.rowCount
    val rowKeys: List<Any?> = object : AbstractList<Any?>() {
        override val size: Int get() = rowCount
        override fun get(index: Int): Any? = frame.getRowKey(index)
    }
    val names = keys.mapIndexed { i, key -> (frame.getColumnName(key) ?: key?.toString() ?: "$i") }.let { unique(it) }
    val declared = keys.map { frame.getColumnClass(it) }
    val types = keys.mapIndexed { i, key ->
        val type = StoredType.of(declared[i]) ?: StoredType.infer(rowKeys.asSequence().mapNotNull { frame.getValueAt(it, key) })
        // A column of lists without any value is still a column of lists
        if (declared[i] == List::class && !type.isList) StoredType.list(StoredType.STRING) else type
    }
    val specs = types.mapIndexed { i, type -> type.spec(names[i]) }
    val writer = ParquetWriter(sink, specs, options)
    val rowBytes = maxOf(1L, estimateRowBytes(frame, keys, rowKeys, types, options))
    val groupRows = maxOf(1L, minOf(rowGroupSize / rowBytes, Int.MAX_VALUE.toLong())).toInt()
    var from = 0
    do {
        val to = minOf(rowKeys.size, from + groupRows)
        // The values of each column read on this thread, as the data frame may not be read from several, column by
        // column where it can; then the columns encoded in parallel
        val values = keys.indices.map { c -> columnValues(frame, keys[c], rowKeys, from, to, types[c]) }
        writer.writeRowGroup(to - from) { c -> values[c] }
        from = to
    } while (from < rowKeys.size)
    val footer = LinkedHashMap<String, String>()
    footer[ParquetKeys.COLUMNS] = buildJsonObject {
        put("types", buildJsonObject { names.forEachIndexed { i, name -> put(name, types[i].name) } })
        val differing = names.indices.filter { declared[it] == Any::class }
        if (differing.isNotEmpty()) put("classes", buildJsonObject { differing.forEach { put(names[it], "Any") } })
    }.toString()
    geoMetadata(frame, keys, rowKeys, names, types)?.let { footer[ParquetKeys.GEO] = it }
    footer.putAll(metadata)
    writer.finish(footer)
}

/**
 * Reads every column not read yet of the Parquet data frame under [this] (itself, or the data frame it wraps or re-maps,
 * as the documents of the applications do), waiting for those being read in the background: before writing or exporting
 * a document opened with range requests, whose columns are read in the background. Nothing to do for other data frames.
 * Without [waitForBackground], those are read again instead: from code blocking the thread on which the background
 * reading announces its columns (the thread of the user interface on the desktop), which would wait forever.
 */
suspend fun DataFrame<*, *, *>.loadAllColumns(waitForBackground: Boolean = true) {
    var frame: DataFrame<*, *, *> = this
    repeat(16) {
        when (frame) {
            is ParquetDataFrame -> return frame.load(waitForBackground = waitForBackground)
            is ReMappedDataFrame<*, *, *> -> frame = frame.originalDataFrame
            else -> return
        }
    }
}

/** The names made unique, a suffix added to the repeated ones. */
private fun unique(names: List<String>): List<String> {
    val seen = HashSet<String>()
    return names.map { name ->
        var n = name
        var i = 1
        while (!seen.add(n)) n = "$name-${i++}"
        n
    }
}

private fun estimateRowBytes(
    frame: DataFrame<Any?, Any?, Any?>,
    keys: List<Any?>,
    rowKeys: List<Any?>,
    types: List<StoredType>,
    options: ParquetOptions,
): Long {
    var total = 0L
    val step = maxOf(1, rowKeys.size / 200)
    for ((c, key) in keys.withIndex()) {
        total += when (types[c].physicalType) {
            PhysicalType.BOOLEAN -> 1
            PhysicalType.INT32, PhysicalType.FLOAT -> 4
            PhysicalType.INT64, PhysicalType.DOUBLE -> 8
            else -> {
                var sum = 0L
                var n = 0
                var r = 0
                while (r < rowKeys.size) {
                    val v = frame.getValueAt(rowKeys[r], key)
                    if (v != null) {
                        sum += when (v) {
                            is String -> v.length + 4L
                            is ByteArray -> v.size + 4L
                            is Geometry -> 16L * (v.numPoints) + 16
                            else -> 16L
                        }
                    }
                    n++
                    r += step
                }
                val sampled = if (n == 0) 4 else sum / n
                // Large values that repeat (the logo of a company in every year): once in the dictionary of the chunk
                if (sampled >= LARGE_VALUE && !types[c].isList) dictionaryRowBytes(frame, key, rowKeys, options) ?: sampled else sampled
            }
        } * (if (types[c].isList) 4 else 1)
    }
    return total
}

/**
 * The physical values of the column [key] for the rows [from, to) taken from the column the data frame holds in memory
 * ([columnSlice]: a column store, the views made of one), without boxing: the doubles, ints, longs and booleans of a
 * column stored as such, the strings of a dictionary. Null for any other column, read as values then.
 */
private fun sliceValues(frame: DataFrame<Any?, Any?, Any?>, key: Any?, from: Int, to: Int, type: StoredType): ColumnValues? {
    if (type.isList || !type.isIdentity) return null
    val slice = frame.columnSlice(key) ?: return null
    val n = to - from
    val column = slice.column
    val addresses = slice.addresses
    // The column itself without nulls (not a view): its values copied at once, every row with one
    val whole = addresses == null && when (column) {
        is DoubleColumn -> column.nulls == null
        is IntColumn -> column.nulls == null
        is LongColumn -> column.nulls == null
        is BooleanColumn -> column.nulls == null
        else -> false
    }
    val mask = if (whole || column is DictionaryColumn<*>) null else presentRows(slice, from, to)
    return when {
        column is DoubleColumn && type.physicalType == PhysicalType.DOUBLE ->
            ColumnValues(ValueKind.DOUBLE, n, mask, doubles = if (whole) column.values.copyOfRange(from, to) else doublesOf(column.values, addresses, from, to))
        column is IntColumn && type.physicalType == PhysicalType.INT32 && type.kClass == Int::class ->
            ColumnValues(ValueKind.INT, n, mask, ints = if (whole) column.values.copyOfRange(from, to) else intsOf(column.values, addresses, from, to, 0))
        column is LongColumn && type.physicalType == PhysicalType.INT64 && type.kClass == Long::class ->
            ColumnValues(ValueKind.LONG, n, mask, longs = if (whole) column.values.copyOfRange(from, to) else longsOf(column.values, addresses, from, to))
        column is BooleanColumn && type.physicalType == PhysicalType.BOOLEAN ->
            ColumnValues(ValueKind.BOOLEAN, n, mask, booleans = if (whole) column.values.copyOfRange(from, to) else booleansOf(column.values, addresses, from, to))
        column is DictionaryColumn<*> && type.kClass == String::class -> {
            // The codes of the dictionary given with the strings: the writer builds its dictionary, its statistics and
            // the bytes of the strings from them, each distinct string once
            val codes = if (addresses == null) column.codes.copyOfRange(from, to) else intsOf(column.codes, addresses, from, to, -1)
            ColumnValues(ValueKind.STRING, n, presentCodes(codes), codes = codes, dictionary = column.dictionary)
        }
        else -> null
    }
}

// The values of the rows [from, to) at the addresses (the rows themselves if none; none has a value of its own, 0 unless
// given), each a loop run [inBlocks]

private fun intsOf(values: IntArray, addresses: IntArray?, from: Int, to: Int, none: Int): IntArray {
    val into = IntArray(to - from)
    inBlocks(from, to) { a, b -> for (r in a until b) { val at = if (addresses == null) r else addresses[r]; into[r - from] = if (at < 0) none else values[at] } }
    return into
}

private fun longsOf(values: LongArray, addresses: IntArray?, from: Int, to: Int): LongArray {
    val into = LongArray(to - from)
    inBlocks(from, to) { a, b -> for (r in a until b) { val at = if (addresses == null) r else addresses[r]; into[r - from] = if (at < 0) 0L else values[at] } }
    return into
}

private fun doublesOf(values: DoubleArray, addresses: IntArray?, from: Int, to: Int): DoubleArray {
    val into = DoubleArray(to - from)
    inBlocks(from, to) { a, b -> for (r in a until b) { val at = if (addresses == null) r else addresses[r]; into[r - from] = if (at < 0) 0.0 else values[at] } }
    return into
}

private fun booleansOf(values: BooleanArray, addresses: IntArray?, from: Int, to: Int): BooleanArray {
    val into = BooleanArray(to - from)
    inBlocks(from, to) { a, b -> for (r in a until b) { val at = if (addresses == null) r else addresses[r]; into[r - from] = at >= 0 && values[at] } }
    return into
}

/** Which of the [codes] stand for a value, null when all do. */
private fun presentCodes(codes: IntArray): BooleanArray? {
    val present = BooleanArray(codes.size)
    val hasNull = BooleanArray(1)
    inBlocks(0, codes.size) { a, b ->
        var smallest = 0
        for (r in a until b) { val c = codes[r]; present[r] = c >= 0; if (c < smallest) smallest = c }
        if (smallest < 0) hasNull[0] = true
    }
    return if (hasNull[0]) present else null
}

/** Which of the rows [from, to) of [slice] have a value, null when all have one. */
private fun presentRows(slice: ColumnSlice, from: Int, to: Int): BooleanArray? {
    val present = BooleanArray(to - from)
    val hasNull = BooleanArray(1)
    inBlocks(from, to) { a, b ->
        var nulls = 0
        for (r in a until b) { val none = slice.isNull(r); present[r - from] = !none; if (none) nulls++ }
        if (nulls > 0) hasNull[0] = true
    }
    return if (hasNull[0]) present else null
}

/** The number of rows whose values are read at once: an array of references small enough for the young generation. */
private const val CHUNK = 1 shl 16

/**
 * The physical values of the column [key] for the rows [from, to): those of a [ParquetDataFrame] whose column is stored
 * as [type] (a document saved again) as they are; else the values read [CHUNK] rows at a time, at once from a
 * [ColumnarDataFrame] or cell by cell, and converted: those already of the physical type taken as they are, the others
 * by [PlatformValues.commonValue] and [StoredType.store]; those that cannot be left out.
 */
private fun columnValues(frame: DataFrame<Any?, Any?, Any?>, key: Any?, rowKeys: List<Any?>, from: Int, to: Int, type: StoredType): ColumnValues {
    if (frame is ParquetDataFrame && key is String && frame.getStoredType(key).name == type.name) frame.physicalValues(key, from, to)?.let { return it }
    sliceValues(frame, key, from, to, type)?.let { return it }
    @Suppress("UNCHECKED_CAST")
    val columnar = frame as? ColumnarDataFrame<Any?>
    val buffer = arrayOfNulls<Any?>(minOf(CHUNK, to - from))
    /** Calls [block] with the values of each chunk of rows and the index of its first row in the row group. */
    fun chunks(block: (Int, Int) -> Unit) {
        var start = from
        while (start < to) {
            val end = minOf(to, start + CHUNK)
            if (columnar?.readColumn(key, start, end, buffer) != true) {
                for (r in start until end) buffer[r - start] = frame.getValueAt(rowKeys[r], key)
            }
            block(start - from, end - start)
            start = end
        }
    }
    val n = to - from
    val kind = type.spec("").kind
    val present = BooleanArray(n)
    fun stored(v: Any): Any? = try { type.store(PlatformValues.commonValue(v)) } catch (e: ClassCastException) { null }
    val element = type.element
    if (element == null) {
        val identity = type.isIdentity
        var booleans: BooleanArray? = null
        var ints: IntArray? = null
        var longs: LongArray? = null
        var floats: FloatArray? = null
        var doubles: DoubleArray? = null
        var objects: Array<Any?>? = null
        when (kind) {
            ValueKind.DOUBLE -> {
                val out = DoubleArray(n).also { doubles = it }
                chunks { at, count ->
                    for (i in 0 until count) {
                        val v = buffer[i] ?: continue
                        out[at + i] = if (identity && v is Double) v else stored(v) as? Double ?: continue
                        present[at + i] = true
                    }
                }
            }
            ValueKind.INT -> {
                val out = IntArray(n).also { ints = it }
                chunks { at, count ->
                    for (i in 0 until count) {
                        val v = buffer[i] ?: continue
                        out[at + i] = if (identity && v is Int) v else stored(v) as? Int ?: continue
                        present[at + i] = true
                    }
                }
            }
            ValueKind.LONG -> {
                val out = LongArray(n).also { longs = it }
                chunks { at, count ->
                    for (i in 0 until count) {
                        val v = buffer[i] ?: continue
                        out[at + i] = if (identity && v is Long) v else stored(v) as? Long ?: continue
                        present[at + i] = true
                    }
                }
            }
            ValueKind.FLOAT -> {
                val out = FloatArray(n).also { floats = it }
                chunks { at, count ->
                    for (i in 0 until count) {
                        val v = buffer[i] ?: continue
                        out[at + i] = if (identity && v is Float) v else stored(v) as? Float ?: continue
                        present[at + i] = true
                    }
                }
            }
            ValueKind.BOOLEAN -> {
                val out = BooleanArray(n).also { booleans = it }
                chunks { at, count ->
                    for (i in 0 until count) {
                        val v = buffer[i] ?: continue
                        out[at + i] = if (v is Boolean) v else stored(v) as? Boolean ?: continue
                        present[at + i] = true
                    }
                }
            }
            ValueKind.STRING, ValueKind.BINARY -> {
                val out = arrayOfNulls<Any?>(n).also { objects = it }
                chunks { at, count ->
                    for (i in 0 until count) {
                        val v = buffer[i] ?: continue
                        out[at + i] = if (identity && v is String) v else stored(v) ?: continue
                        present[at + i] = true
                    }
                }
            }
        }
        return ColumnValues(kind, n, if (present.all { it }) null else present, booleans, ints, longs, floats, doubles, objects)
    }
    // A list: the elements of all the rows, and where those of each row start
    val offsets = IntArray(n + 1)
    val elements = ArrayList<Any?>()
    chunks { at, count ->
        for (i in 0 until count) {
            val v = buffer[i]?.let { PlatformValues.commonValue(it) }
            if (v != null) {
                present[at + i] = true
                for (e in type.elements(v)) elements += e?.let { PlatformValues.commonValue(it) }?.let { runCatching { element.store(it) }.getOrNull() }
            }
            offsets[at + i + 1] = elements.size
        }
    }
    val m = elements.size
    val elementPresent = BooleanArray(m) { elements[it] != null }
    return ColumnValues(
        kind, n, if (present.all { it }) null else present,
        booleans = if (kind == ValueKind.BOOLEAN) BooleanArray(m) { elements[it] as? Boolean ?: false } else null,
        ints = if (kind == ValueKind.INT) IntArray(m) { elements[it] as? Int ?: 0 } else null,
        longs = if (kind == ValueKind.LONG) LongArray(m) { elements[it] as? Long ?: 0L } else null,
        floats = if (kind == ValueKind.FLOAT) FloatArray(m) { elements[it] as? Float ?: 0f } else null,
        doubles = if (kind == ValueKind.DOUBLE) DoubleArray(m) { elements[it] as? Double ?: 0.0 } else null,
        objects = if (kind == ValueKind.STRING || kind == ValueKind.BINARY) Array(m) { elements[it] } else null,
        offsets = offsets,
        elementPresent = if (elementPresent.all { it }) null else elementPresent,
    )
}

/**
 * The GeoParquet metadata (version [GeoParquet.VERSION]) of the geometry columns, or null if there are none: their
 * geometries are in the longitudes and latitudes of WGS84 (OGC:CRS84, the crs of both the metadata and the Parquet type
 * left out), in columns of the GEOMETRY type of Parquet with its statistics (by [ParquetWriter]).
 */
private fun geoMetadata(frame: DataFrame<Any?, Any?, Any?>, keys: List<Any?>, rowKeys: List<Any?>, names: List<String>, types: List<StoredType>): String? {
    val geometries = types.indices.filter { !types[it].isList && StoredType.isGeometry(types[it].kClass) }
    if (geometries.isEmpty()) return null
    return buildJsonObject {
        put("version", GeoParquet.VERSION)
        put("primary_column", names[geometries.first()])
        put("columns", buildJsonObject {
            for (c in geometries) {
                val kinds = LinkedHashSet<String>()
                // The bounding box of the column: [xmin, ymin, xmax, ymax]
                var xmin = Double.POSITIVE_INFINITY
                var ymin = Double.POSITIVE_INFINITY
                var xmax = Double.NEGATIVE_INFINITY
                var ymax = Double.NEGATIVE_INFINITY
                for (row in rowKeys) {
                    val geometry = frame.getValueAt(row, keys[c]) as? Geometry ?: continue
                    kinds += IsoWkb.typeName(geometry)
                    val envelope = geometry.envelopeInternal
                    if (!envelope.isNull) {
                        xmin = minOf(xmin, envelope.minX)
                        ymin = minOf(ymin, envelope.minY)
                        xmax = maxOf(xmax, envelope.maxX)
                        ymax = maxOf(ymax, envelope.maxY)
                    }
                }
                put(names[c], buildJsonObject {
                    put("encoding", "WKB")
                    put("geometry_types", buildJsonArray { kinds.sorted().forEach { add(JsonPrimitive(it)) } })
                    if (xmin <= xmax) put("bbox", buildJsonArray { listOf(xmin, ymin, xmax, ymax).forEach { add(JsonPrimitive(it)) } })
                })
            }
        })
    }.toString()
}

/** The size of the values (bytes, on average) from which [dictionaryRowBytes] looks whether they repeat. */
private const val LARGE_VALUE = 256L

/**
 * The bytes of a row of the column [key] of texts or bytes written with a dictionary, as [ParquetWriter] writes it when
 * its values repeat (at most one distinct value for two) and fit [ParquetOptions.byteArrayDictionarySize]: each distinct
 * value once, and an index per row; null when they do not, or when the values are of another kind. All the rows are
 * read: a sample tells the size of the values, not how often they repeat.
 */
private fun dictionaryRowBytes(frame: DataFrame<Any?, Any?, Any?>, key: Any?, rowKeys: List<Any?>, options: ParquetOptions): Long? {
    if (rowKeys.isEmpty()) return null
    val distinct = HashSet<Any>()
    var distinctBytes = 0L
    var present = 0
    for (row in rowKeys) {
        val value = frame.getValueAt(row, key) ?: continue
        present++
        val (entry, bytes) = when (value) {
            is ByteArray -> ContentKey(value) to value.size.toLong()
            is String -> value to value.length.toLong()
            else -> return null
        }
        if (distinct.add(entry)) {
            distinctBytes += 4 + bytes
            if (distinctBytes > options.byteArrayDictionarySize) return null
        }
    }
    if (present == 0 || distinct.size > present / 2) return null
    return distinctBytes / rowKeys.size + 4
}

/** A byte array compared by its content. */
private class ContentKey(val bytes: ByteArray) {
    private val hash = bytes.contentHashCode()

    override fun hashCode(): Int = hash

    override fun equals(other: Any?): Boolean = other is ContentKey && other.bytes.contentEquals(bytes)
}
