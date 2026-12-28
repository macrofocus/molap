/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.TestTools
import org.molap.io.ByteArraySink
import org.molap.io.ByteArraySource
import org.molap.io.runNow
import org.molap.serialization.JavaColor
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.io.WKTReader
import org.molap.dataframe.AbstractDataFrame
import org.molap.dataframe.DataFrame
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** A data frame of columns of values, for the tests. */
class ColumnsDataFrame(private val names: List<String>, private val classes: List<KClass<*>>, private val values: List<List<Any?>>) : AbstractDataFrame<Int, String, Any?>() {
    override val rowIndex: UniqueIndex<Int> = IntegerRangeUniqueIndex(0, (values.firstOrNull()?.size ?: 0) - 1)
    override val columnIndex: UniqueIndex<String> = DefaultUniqueIndex(*names.toTypedArray())
    override fun getRowClass(row: Int): KClass<*> = Any::class
    override fun getColumnClass(column: String): KClass<*> = classes[columnIndex.getAddress(column)]
    override fun getValueAt(row: Int, column: String): Any? = values[columnIndex.getAddress(column)][row]
}

/** Writes data frames with each type of the applications, reads them back, and has pyarrow and DuckDB read them. */
class ParquetWriterTest {
    private val n = 3000
    private val wkt = WKTReader()
    private val shapes = listOf("POINT (1 2)", "POLYGON ((0 0, 1 0, 1 1, 0 1, 0 0))", "LINESTRING (0 0, 3 4)").map { wkt.read(it) }

    private fun frame(): DataFrame<Int, String, Any?> {
        val columns = linkedMapOf<String, Pair<KClass<*>, (Int) -> Any?>>(
            "double" to (Double::class to { i -> if (i % 10 == 3) null else i * 1.5 }),
            "int" to (Int::class to { i -> i - 1500 }),
            "long" to (Long::class to { i -> i * 10_000_000_000L }),
            "float" to (Float::class to { i -> i / 8f }),
            "short" to (Short::class to { i -> (i - 100).toShort() }),
            "byte" to (Byte::class to { i -> (i % 200 - 100).toByte() }),
            "boolean" to (Boolean::class to { i -> if (i % 17 == 0) null else i % 2 == 0 }),
            "string" to (String::class to { i -> if (i % 9 == 0) null else "text ${i * 31 % 1000} é" }),
            "category" to (String::class to { i -> listOf("north", "south", "east", "west")[i % 4] }),
            "char" to (Char::class to { i -> 'A' + i % 26 }),
            "instant" to (Instant::class to { i -> Instant.fromEpochSeconds(1_700_000_000L + i * 60L, (i % 1000) * 1_001_000L) }),
            "date" to (LocalDate::class to { i -> LocalDate.fromEpochDays(10_000 + i) }),
            "dateTime" to (LocalDateTime::class to { i -> LocalDateTime(2020, 1 + i % 12, 1 + i % 28, i % 24, i % 60, i % 60, (i % 1000) * 1_000) }),
            "time" to (LocalTime::class to { i -> LocalTime.fromMillisecondOfDay(i * 1000) }),
            "color" to (JavaColor::class to { i -> JavaColor((0xff shl 24) or (i * 2654435761L).toInt() and 0xffffff or (0xff shl 24)) }),
            "bytes" to (ByteArray::class to { i -> if (i % 5 == 0) null else ByteArray(i % 7) { (it * i).toByte() } }),
            "geometry" to (Geometry::class to { i -> if (i % 4 == 0) null else shapes[i % 3] }),
            "ints" to (IntArray::class to { i -> if (i % 6 == 0) null else IntArray(i % 4) { it + i } }),
            "doubles" to (DoubleArray::class to { i -> DoubleArray(i % 3) { it * 0.5 } }),
            "list" to (List::class to { i -> if (i % 8 == 0) null else (0 until i % 3).map { "v$it" } }),
            "any" to (Any::class to { i -> if (i % 2 == 0) i else i + 0.5 }),
        )
        return ColumnsDataFrame(columns.keys.toList(), columns.values.map { it.first }, columns.values.map { (_, f) -> List(n) { f(it) } })
    }

    private val variants = listOf(
        "default" to ParquetOptions(),
        "plain" to ParquetOptions(dictionary = false),
        "delta" to ParquetOptions(dictionary = false, deltaIntegers = true, byteStreamSplit = true),
        "uncompressed" to ParquetOptions(codec = Codec.UNCOMPRESSED),
        "gzip" to ParquetOptions(codec = Codec.GZIP),
        "snappy" to ParquetOptions(codec = Codec.SNAPPY),
        "zstd" to ParquetOptions(codec = Codec.ZSTD),
        "zstd 1, small pages" to ParquetOptions(codec = Codec.ZSTD, level = 1, pageSize = 2048),
        "zstd 9, plain" to ParquetOptions(codec = Codec.ZSTD, level = 9, dictionary = false, byteStreamSplit = true),
        "small pages" to ParquetOptions(pageSize = 2048),
        // Dictionaries full early: their chunks go on PLAIN (lists to the end of their row)
        "small dictionaries" to ParquetOptions(dictionarySize = 1024, byteArrayDictionarySize = 1024, pageSize = 4096),
    )

    private fun write(frame: DataFrame<Int, String, Any?>, options: ParquetOptions, rowGroupSize: Long = 128L shl 20): ByteArray =
        ByteArraySink().also { frame.writeParquet(it, options, mapOf("extra" to "kept"), rowGroupSize) }.toByteArray()

    /**
     * Large values repeated over the rows (the logo of a company in every year of a list): sized once in the row groups,
     * so that a single group holds them in its dictionary rather than each group storing them again.
     */
    @Test
    fun repeatedLargeValuesInASingleRowGroup() {
        val random = java.util.Random(7)
        val logos = List(100) { ByteArray(4000).also { bytes -> random.nextBytes(bytes) } }
        // 2,000 rows, a logo for most of them, 800 kB of logos in all but 7 MB if each row had its own
        val rows = 2000
        val frame = org.molap.dataframe.columnStoreOf(
            "Year" to org.molap.dataframe.intColumnOf(*IntArray(rows) { 2000 + it / 100 }),
            "Logo" to org.molap.dataframe.dataColumnOf(ByteArray::class, List(rows) { if (it % 8 == 0) null else logos[it % 100] }),
        )
        val bytes = write(frame, ParquetOptions(), rowGroupSize = 1L shl 20)
        val read = runNow { ParquetDataFrame.open(ByteArraySource(bytes)) }
        assertEquals(1, read.file.metadata.rowGroups.size)
        assertTrue(bytes.size < 500_000, "${bytes.size} bytes")
        assertContentEquals(logos[1], read.getValueAt(1, "Logo") as ByteArray)
        assertEquals(null, read.getValueAt(8, "Logo"))
        // Not repeated: as many groups as their size takes
        val distinct = org.molap.dataframe.columnStoreOf(
            "Logo" to org.molap.dataframe.dataColumnOf(ByteArray::class, List(rows) { ByteArray(1000).also { b -> random.nextBytes(b) } }),
        )
        assertTrue(runNow { ParquetDataFrame.open(ByteArraySource(write(distinct, ParquetOptions(), rowGroupSize = 1L shl 20))) }.file.metadata.rowGroups.size > 1)
    }

    /**
     * The dictionaries of integers of a narrow range and of strings of a dictionary built in chunks of the rows, the
     * pages encoded in parallel (ParallelGroups.forced): the same file, byte for byte, as one after the other. With
     * values that repeat, that stop repeating after 4096 rows or after 65,536, nulls (left to the sequential build),
     * a dictionary that fills up.
     */
    @Test
    fun dictionariesInChunksWriteTheSameFile() {
        val random = java.util.Random(31)
        val rows = 70_000
        val frame = org.molap.dataframe.columnStoreOf(
            "few" to org.molap.dataframe.intColumnOf(*IntArray(rows) { random.nextInt(100) - 50 }),
            "later" to org.molap.dataframe.intColumnOf(*IntArray(rows) { if (it < 4096) it % 10 else it % 60_000 }),
            "many" to org.molap.dataframe.intColumnOf(*IntArray(rows) { random.nextInt(1 shl 15) }),
            "wide" to org.molap.dataframe.intColumnOf(*IntArray(rows) { random.nextInt() }),
            "name" to org.molap.dataframe.dataColumnOf(String::class, List(rows) { "n${random.nextInt(2000)}" }),
            "nulls" to org.molap.dataframe.dataColumnOf(String::class, List(rows) { if (it % 7 == 0) null else "v${it % 40}" }),
        )
        for (options in listOf(ParquetOptions(), ParquetOptions(codec = Codec.SNAPPY, pageSize = 4096), ParquetOptions(dictionarySize = 1024, byteArrayDictionarySize = 1024))) {
            val expected = write(frame, options)
            org.molap.dataframe.ParallelGroups.forced = true
            val actual = try { write(frame, options) } finally { org.molap.dataframe.ParallelGroups.forced = false }
            assertContentEquals(expected, actual)
        }
    }

    @Test
    fun roundTrips() {
        val frame = frame()
        for ((name, options) in variants + listOf("row groups" to ParquetOptions())) {
            val bytes = write(frame, options, if (name == "row groups") 20_000 else 128L shl 20)
            val read = runNow { ParquetDataFrame.open(ByteArraySource(bytes)) }
            if (name == "row groups") assertTrue(read.file.metadata.rowGroups.size > 3, "row groups")
            assertEquals("kept", read.file.metadata("extra"))
            // The bounding box and types of the geometries of each chunk (POINT (1 2), the square, LINESTRING (0 0, 3 4))
            val geometryChunks = read.file.metadata.rowGroups.map { g -> g.columns.first { it.metaData!!.pathInSchema == listOf("geometry") }.metaData!!.geospatialStatistics!! }
            assertEquals(BoundingBox(0.0, 3.0, 0.0, 4.0), geometryChunks.first().bbox, name)
            assertEquals(listOf(1, 2, 3), geometryChunks.first().geospatialTypes, name)
            // The page index of each chunk: its first data page where the chunk says, from row 0
            for (chunk in read.file.metadata.rowGroups.first().columns) {
                val location = ParquetThrift.readOffsetIndex(bytes.copyOfRange(chunk.offsetIndexOffset!!.toInt(), chunk.offsetIndexOffset.toInt() + chunk.offsetIndexLength!!)).pageLocations.first()
                assertEquals(chunk.metaData!!.dataPageOffset, location.offset, name)
                assertEquals(0L, location.firstRowIndex, name)
            }
            val ints = read.file.metadata.rowGroups.first().columns.first { it.metaData!!.pathInSchema == listOf("int") }
            val intIndex = ParquetThrift.readColumnIndex(bytes.copyOfRange(ints.columnIndexOffset!!.toInt(), ints.columnIndexOffset.toInt() + ints.columnIndexLength!!))
            assertEquals(BoundaryOrder.ASCENDING, intIndex.boundaryOrder, name)
            assertEquals(frame.columnCount, read.columnCount)
            for (c in 0 until frame.columnCount) {
                val column = frame.getColumnKey(c)
                val expectedClass = frame.getColumnClass(column)
                assertEquals(expectedClass, read.getColumnClass(column), "$name: class of $column")
                for (row in 0 until n) {
                    val expected = frame.getValueAt(row, column)
                    val actual = read.getValueAt(row, column)
                    val message = "$name: $column at $row"
                    when (expected) {
                        is ByteArray -> assertContentEquals(expected, actual as ByteArray, message)
                        is IntArray -> assertContentEquals(expected, actual as IntArray, message)
                        is DoubleArray -> assertContentEquals(expected, actual as DoubleArray, message)
                        is Geometry -> assertTrue(expected.equalsExact(actual as Geometry), message)
                        // A column of numbers of any class is stored as doubles
                        is Int -> if (column == "any") assertEquals(expected.toDouble(), actual, message) else assertEquals(expected, actual, message)
                        else -> assertEquals(expected, actual, message)
                    }
                }
            }
        }
    }

    @Test
    fun columnsAreReadWhenUsed() {
        val read = runNow { ParquetDataFrame.open(ByteArraySource(write(frame(), ParquetOptions()))) }
        assertTrue(read.columns().none { read.isLoaded(it) })
        read.getValueAt(0, "int")
        assertEquals(listOf("int"), read.columns().filter { read.isLoaded(it) })
        read.setValueAt(5, "double", 42.0)
        assertEquals(42.0, read.getValueAt(5, "double"))
        assertEquals(1.5, read.getValueAt(1, "double"))
    }

    /** pyarrow reads what is written, with the logical types and statistics. */
    @Test
    fun readByOtherTools() {
        val python = TestTools.requirePyarrow()
        for ((name, options) in variants) {
            val file = File.createTempFile("molap-", ".parquet")
            try {
                file.writeBytes(write(frame(), options, 30_000))
                val script = """
                    import pyarrow.parquet as pq, json, sys
                    t = pq.read_table(sys.argv[1])
                    md = pq.ParquetFile(sys.argv[1]).metadata
                    rg = md.row_group(0)
                    print(json.dumps({
                      "rows": t.num_rows,
                      "types": {f.name: str(f.type) for f in t.schema},
                      "double_sum": sum(x for x in t.column("double").to_pylist() if x is not None),
                      "string_5": t.column("string").to_pylist()[5],
                      "ints_7": t.column("ints").to_pylist()[7],
                      "instant_1": str(t.column("instant").to_pylist()[1]),
                      "date_2": str(t.column("date").to_pylist()[2]),
                      "int_min": rg.column(1).statistics.min, "int_max": rg.column(1).statistics.max,
                      "nulls": rg.column(0).statistics.null_count,
                      "geo": "geo" in md.metadata[b"geo"].decode() if b"geo" in md.metadata else False,
                      "geo_bbox": json.loads(md.metadata[b"geo"])["columns"]["geometry"].get("bbox"),
                      "page_index": [rg.column(1).has_offset_index, rg.column(1).has_column_index],
                      "geo_statistics": (lambda g: [g.xmin, g.xmax, g.ymin, g.ymax, sorted(g.geospatial_types)])(rg.column([rg.column(i).path_in_schema for i in range(rg.num_columns)].index("geometry")).geo_statistics),
                    }))
                """.trimIndent()
                val process = ProcessBuilder(python, "-I", "-c", script, file.path).redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().readText()
                assertTrue(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0, "$name: pyarrow failed: $output")
                val json = kotlinx.serialization.json.Json.parseToJsonElement(output.lines().last { it.startsWith("{") }) as kotlinx.serialization.json.JsonObject
                assertEquals(n.toString(), json["rows"].toString(), name)
                val types = json["types"] as kotlinx.serialization.json.JsonObject
                // to the microsecond, as Polars and pandas write them
                assertEquals("\"timestamp[us, tz=UTC]\"", types["instant"].toString(), name)
                assertEquals("\"timestamp[us]\"", types["dateTime"].toString(), name)
                assertEquals("\"2023-11-14 22:14:20.001001+00:00\"", json["instant_1"].toString(), name)
                assertEquals("\"date32[day]\"", types["date"].toString(), name)
                assertEquals("\"int16\"", types["short"].toString(), name)
                assertEquals("\"list<element: int32>\"", types["ints"].toString(), name)
                assertEquals("\"string\"", types["string"].toString(), name)
                val expectedSum = (0 until n).filter { it % 10 != 3 }.sumOf { it * 1.5 }
                assertEquals(expectedSum, json["double_sum"].toString().toDouble(), 1e-6, name)
                assertEquals("\"text 155 é\"", json["string_5"].toString(), name)
                assertEquals("[7,8,9]", json["ints_7"].toString(), name)
                assertEquals("\"1970-01-28\"".length, json["date_2"].toString().length, name)
                assertEquals(-1500, json["int_min"].toString().toInt(), name)
                assertEquals("[0.0,0.0,3.0,4.0]", json["geo_bbox"].toString(), name)
                assertEquals("[true,true]", json["page_index"].toString(), name)
                assertEquals("[0.0,3.0,0.0,4.0,[1,2,3]]", json["geo_statistics"].toString(), name)
            } finally {
                file.delete()
            }
        }
    }

    /** DuckDB, if installed, reads what is written, with the default codec and zstd. */
    @Test
    fun readByDuckDb() {
        val duckdb = TestTools.require("duckdb")
        val variants = listOf(
            "default" to ParquetOptions(),
            "zstd" to ParquetOptions(codec = Codec.ZSTD),
            "zstd 1, small pages" to ParquetOptions(codec = Codec.ZSTD, level = 1, pageSize = 2048),
            "zstd 19, plain" to ParquetOptions(codec = Codec.ZSTD, level = 19, dictionary = false),
            "zstd, small dictionaries" to ParquetOptions(codec = Codec.ZSTD, dictionarySize = 1024, byteArrayDictionarySize = 1024),
        )
        for ((name, options) in variants) {
            val file = File.createTempFile("molap-", ".parquet")
            try {
                file.writeBytes(write(frame(), options))
                val sql = "select count(*), sum(\"int\"), count(geometry), max(category), sum(double), max(string), sum(len(ints)) from '${file.path}';" +
                    " select string_agg(distinct compression, ' ') from parquet_metadata('${file.path}');"
                val process = ProcessBuilder(duckdb, "-csv", "-noheader", "-c", sql).redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().readText().trim()
                assertTrue(process.waitFor(60, TimeUnit.SECONDS), output)
                val sum = (0 until n).sumOf { (it - 1500).toLong() }
                val doubles = (0 until n).filter { it % 10 != 3 }.sumOf { it * 1.5 }
                val ints = (0 until n).filter { it % 6 != 0 }.sumOf { it % 4 }
                val lines = output.lines()
                assertEquals("$n,$sum,${(0 until n).count { it % 4 != 0 }},west,$doubles,\"text 999 é\",$ints", lines[lines.size - 2], "$name: $output")
                assertEquals(if (options.codec == Codec.ZSTD) "ZSTD" else "BROTLI", lines.last(), "$name: $output")
            } finally {
                file.delete()
            }
        }
    }

    /** The encodings of the data pages of the chunk of [column] in the first row group, in order. */
    private fun pageEncodings(bytes: ByteArray, column: String): List<Int> {
        val file = runNow { ParquetDataFrame.open(ByteArraySource(bytes)) }.file
        val chunk = file.metadata.rowGroups.first().columns.first { it.metaData!!.pathInSchema.first() == column }
        val locations = ParquetThrift.readOffsetIndex(bytes.copyOfRange(chunk.offsetIndexOffset!!.toInt(), chunk.offsetIndexOffset.toInt() + chunk.offsetIndexLength!!)).pageLocations
        return locations.map { location -> ParquetThrift.readPageHeader(CompactReader(bytes, location.offset.toInt())).dataPageHeader!!.encoding }
    }

    /**
     * Long values that repeat (geometries as WKB, the same from year to year) keep their dictionary past the 1 MiB of
     * the numbers, and a dictionary that fills up goes on with PLAIN pages for the rest of the chunk, as pyarrow's.
     */
    @Test
    fun dictionariesOfLongValues() {
        // 400 polygons of 251 points (about 4 KB each as WKB, 1.6 MB of distinct values), each in 5 rows: 400 rows apart
        // (farther than a page, where the compression does not see them), or one after the other
        val polygons = List(400) { k ->
            val ring = (0..250).joinToString(", ") { i -> val a = (i % 250) * 2 * Math.PI / 250; "${k + Math.cos(a)} ${Math.sin(a) + k % 7}" }
            wkt.read("POLYGON (($ring))")
        }
        val rows = 2000
        fun frame(polygon: (Int) -> Int) = ColumnsDataFrame(listOf("id", "geometry"), listOf(Int::class, Geometry::class), listOf(List(rows) { it }, List(rows) { polygons[polygon(it)] }))
        val spread = frame { it % 400 }
        val default = write(spread, ParquetOptions(codec = Codec.ZSTD))
        val plain = write(spread, ParquetOptions(codec = Codec.ZSTD, dictionary = false))
        assertEquals(setOf(Encoding.RLE_DICTIONARY), pageEncodings(default, "geometry").toSet())
        assertTrue(default.size * 3 < plain.size, "${default.size} bytes with a dictionary, ${plain.size} without")
        // A dictionary of 1 MiB: the rows of the first 250 or so polygons, then PLAIN
        val full = write(frame { it / 5 }, ParquetOptions(codec = Codec.ZSTD, byteArrayDictionarySize = 1 shl 20))
        val encodings = pageEncodings(full, "geometry")
        assertEquals(Encoding.RLE_DICTIONARY, encodings.first())
        assertEquals(Encoding.PLAIN, encodings.last())
        for ((bytes, polygon) in listOf(default to { r: Int -> r % 400 }, full to { r: Int -> r / 5 })) {
            val read = runNow { ParquetDataFrame.open(ByteArraySource(bytes)) }
            for (row in 0 until rows) assertTrue(polygons[polygon(row)].equalsExact(read.getValueAt(row, "geometry") as Geometry), "row $row")
        }
    }

    /** NaN written as nulls, as pandas writes them through pyarrow, or as NaN. */
    @Test
    fun nanAsNull() {
        val frame = ColumnsDataFrame(
            listOf("double", "float", "doubles"), listOf(Double::class, Float::class, DoubleArray::class),
            listOf(
                listOf(1.0, Double.NaN, null, 4.0),
                listOf(Float.NaN, 2f, 3f, null),
                listOf(doubleArrayOf(1.0, Double.NaN), doubleArrayOf(), null, doubleArrayOf(Double.NaN)),
            ),
        )
        val read = runNow { ParquetDataFrame.open(ByteArraySource(write(frame, ParquetOptions(nanAsNull = true)))) }
        assertEquals(listOf(1.0, null, null, 4.0), (0..3).map { read.getValueAt(it, "double") })
        assertEquals(listOf(null, 2f, 3f, null), (0..3).map { read.getValueAt(it, "float") })
        assertEquals(1L, read.file.metadata.rowGroups.first().columns.first().metaData!!.statistics!!.nullCount!! - 1)
        val kept = runNow { ParquetDataFrame.open(ByteArraySource(write(frame, ParquetOptions()))) }
        assertTrue((kept.getValueAt(1, "double") as Double).isNaN())
        assertTrue((kept.getValueAt(0, "float") as Float).isNaN())
    }
}
