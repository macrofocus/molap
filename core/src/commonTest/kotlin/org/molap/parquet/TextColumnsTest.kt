/*
 * Copyright (c) 2027 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteArraySink
import org.molap.io.ByteArraySource
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.ObjectColumn
import org.molap.dataframe.ParallelGroups
import org.molap.dataframe.columnSlice
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.readValues
import org.molap.io.runNow
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The strings of a Parquet file as a column of a data frame: coded from the dictionaries and the bytes of its pages, the
 * same column (its kind, its codes, the order of its dictionary) as the one made of the strings themselves.
 */
class TextColumnsTest {
    private val random = Random(5)
    private val n = 5000

    private val columns: Map<String, List<String?>> = mapOf(
        "few" to List(n) { "c${random.nextInt(7)}" },
        "fewNulls" to List(n) { if (random.nextInt(5) == 0) null else "c${random.nextInt(7)}" },
        "many" to List(n) { "id${random.nextInt(1200)}" },
        "manyNulls" to List(n) { if (it in 1000 until 2000 || random.nextInt(9) == 0) null else "id${random.nextInt(900)}" },
        // few values, then many: the dictionary fills up within a row group
        "filling" to List(n) { if (it % 2500 < 1500) "few${random.nextInt(40)}" else "then${random.nextInt(700)}" },
        // other values in each row group, those of the first again at the end
        "changing" to List(n) { "g${(it / 900) % 4}-${random.nextInt(20)}" },
        "one" to List(n) { "same" },
        "nulls" to List(n) { null },
        "empty" to List(n) { if (it % 3 == 0) "" else if (it % 3 == 1) " " else null },
        "unicode" to List(n) { listOf("é", "e\u0301", "日本", "\uD83D\uDE00", "a\u0000b", "a", "\uFFFD")[random.nextInt(7)] },
        // 31 * 'A' + 'a' == 31 * 'B' + 'B': the same hash
        "collisions" to List(n) { listOf("AaAa", "BBBB", "AaBB", "BBAa")[random.nextInt(4)] },
        "unique" to List(n) { "u$it" },
        "mostlyUnique" to List(n) { if (it % 3 == 0) "x" else "u$it" },
        "long" to List(n) { "long ".repeat(40) + random.nextInt(30) },
    )
    private val store = columnStoreOf(*columns.map { (name, values) -> name to dataColumnOf(String::class, values) }.toTypedArray())

    private val layouts = listOf(
        ParquetOptions() to (128L shl 20),
        ParquetOptions(codec = Codec.SNAPPY, pageSize = 2000) to 500_000L,
        ParquetOptions(codec = Codec.UNCOMPRESSED, dictionary = false, pageSize = 3000) to 500_000L,
        // dictionaries that fill up, the rest of the chunk PLAIN
        ParquetOptions(codec = Codec.SNAPPY, byteArrayDictionarySize = 2000, pageSize = 1000) to 800_000L,
    )

    @AfterTest
    fun restore() { ParallelGroups.forced = false }

    private fun open(bytes: ByteArray) = runNow { ParquetDataFrame.open(ByteArraySource(bytes)) }

    private fun assertSameColumn(expected: DataColumn<*>, actual: DataColumn<*>, message: String) {
        assertEquals(expected::class, actual::class, message)
        if (expected is DictionaryColumn<*>) {
            assertEquals(expected.dictionary, (actual as DictionaryColumn<*>).dictionary, message)
            assertContentEquals(expected.codes, actual.codes, message)
        } else assertEquals(expected.toList(), actual.toList(), message)
    }

    /** The encodings of the data pages of the first chunk of a column. */
    private fun encodings(bytes: ByteArray, file: ParquetFile, column: String): List<Int> {
        val (start, length) = file.chunkRanges(file.column(column)!!)[0]
        val encodings = ArrayList<Int>()
        var position = start.toInt()
        while (position < start.toInt() + length) {
            val reader = CompactReader(bytes, position)
            val header = ParquetThrift.readPageHeader(reader)
            header.dataPageHeader?.let { encodings.add(it.encoding) }
            position = reader.position + header.compressedPageSize
        }
        return encodings
    }

    @Test
    fun theColumnOfTheStringsThemselves() {
        for ((k, layout) in layouts.withIndex()) {
            val bytes = ByteArraySink().also { store.writeParquet(it, layout.first, rowGroupSize = layout.second) }.toByteArray()
            for (forced in listOf(false, true)) {
                ParallelGroups.forced = forced
                val frame = open(bytes)
                if (k > 0) assertTrue(frame.file.metadata.rowGroups.size > 1, "layout $k of one row group")
                if (k == 3) assertEquals(listOf(Encoding.RLE_DICTIONARY, Encoding.PLAIN), encodings(bytes, frame.file, "filling").distinct())
                for ((name, values) in columns) {
                    val message = "$name, layout $k, forced $forced"
                    val expected = DataColumnBuilder(String::class, n, lenient = true).addAll(values).build()
                    assertSameColumn(expected, frame.columnSlice(name)!!.column, message)
                    assertEquals(values, frame.readValues(name).toList(), message)
                    assertEquals(values[n - 1], frame.getValueAt(n - 1, name), message)
                    // the strings themselves from the file, whatever the data frame does
                    val read = runNow { frame.file.read(frame.file.column(name)!!) }
                    assertNull(read.codes, message)
                    assertEquals(values, read.objects!!.toList(), message)
                }
            }
            ParallelGroups.forced = false
        }
    }

    @Test
    fun theRowGroupsChosen() {
        val bytes = ByteArraySink().also { store.writeParquet(it, layouts[1].first, rowGroupSize = layouts[1].second) }.toByteArray()
        val file = runNow { ParquetFile.open(ByteArraySource(bytes)) }
        val sizes = file.metadata.rowGroups.map { it.numRows.toInt() }
        val last = sizes.lastIndex
        val frame = ParquetDataFrame.of(file, rowGroups = listOf(last, 0))
        for ((name, values) in columns) {
            val expected = values.subList(n - sizes[last], n) + values.subList(0, sizes[0])
            assertEquals(expected, frame.readValues(name).toList(), name)
            assertSameColumn(DataColumnBuilder(String::class, lenient = true).addAll(expected).build(), frame.columnSlice(name)!!.column, name)
        }
    }

    @Test
    fun writtenAgainAndChanged() {
        val frame = open(ByteArraySink().also { store.writeParquet(it, layouts[1].first, rowGroupSize = layouts[1].second) }.toByteArray())
        val again = open(ByteArraySink().also { frame.writeParquet(it, layouts[3].first, rowGroupSize = layouts[3].second) }.toByteArray())
        for ((name, values) in columns) assertEquals(values, again.readValues(name).toList(), name)

        val before = frame.columnSlice("few")!!.column
        frame.setValueAt(3, "few", "changed")
        frame.setValueAt(4, "few", null)
        val changed = columns.getValue("few").toMutableList().also { it[3] = "changed"; it[4] = null }
        assertEquals(changed, frame.readValues("few").toList())
        assertEquals(changed, frame.columnSlice("few")!!.column.toList())
        assertEquals(columns.getValue("few"), before.toList())
        // and a column held as its strings
        frame.setValueAt(0, "unique", "other")
        assertEquals("other", frame.columnSlice("unique")!!.column[0])
    }

    /** Different bytes that are not UTF-8 read as the same string: one value of the dictionary. */
    @Test
    fun bytesThatAreNotUtf8() {
        for (dictionary in listOf(true, false)) {
            val values = List(60) { "text-${"XYZ"[it % 3]}" }
            val bytes = ByteArraySink().also { columnStoreOf("t" to dataColumnOf(String::class, values)).writeParquet(it, ParquetOptions(codec = Codec.UNCOMPRESSED, dictionary = dictionary)) }.toByteArray()
            for (i in 5 until bytes.size) if (bytes[i - 1] == '-'.code.toByte() && bytes[i - 2] == 't'.code.toByte()) {
                if (bytes[i] == 'X'.code.toByte()) bytes[i] = 0xFF.toByte()
                if (bytes[i] == 'Y'.code.toByte()) bytes[i] = 0xFE.toByte()
            }
            val column = open(bytes).columnSlice("t")!!.column as DictionaryColumn<*>
            assertEquals(listOf<Any?>("text-\uFFFD", "text-Z"), column.dictionary)
            assertEquals(values.map { if (it == "text-Z") it else "text-\uFFFD" }, column.toList())
        }
    }

    @Test
    fun damagedStrings() {
        val bytes = ByteArraySink().also {
            columnStoreOf("t" to dataColumnOf(String::class, List(100) { "value${it % 10}" })).writeParquet(it, ParquetOptions(codec = Codec.UNCOMPRESSED, dictionary = false))
        }.toByteArray()
        // the length of the 50th string (each of 4 + 6 bytes) past the end of the page
        val first = (0 until bytes.size).first { i -> "value0".indices.all { bytes[i + it] == "value0"[it].code.toByte() } } - 4
        for (length in listOf(100_000, -1, Int.MAX_VALUE)) {
            val damaged = bytes.copyOf().also { org.molap.io.LittleEndian.putInt(it, first + 50 * 10, length) }
            assertFailsWith<IllegalArgumentException> { open(damaged).columnSlice("t") }
        }
    }

    /** The pages of a chunk that refer to a dictionary, the file cut so that its dictionary page is not read. */
    @Test
    fun withoutItsDictionary() {
        val bytes = ByteArraySink().also {
            columnStoreOf("t" to dataColumnOf(String::class, List(100) { "value${it % 10}" })).writeParquet(it, ParquetOptions(codec = Codec.UNCOMPRESSED))
        }.toByteArray()
        val file = runNow { ParquetFile.open(ByteArraySource(bytes)) }
        val meta = file.metadata.rowGroups[0].columns[0].metaData!!
        val from = (meta.dataPageOffset - meta.dictionaryPageOffset!!).toInt()
        val chunk = bytes.copyOfRange(meta.dictionaryPageOffset!!.toInt(), (meta.startOffset + meta.totalCompressedSize).toInt())
        for (coded in listOf(true, false)) {
            assertEquals("value7", file.decode(file.columns[0], listOf(chunk), null, coded).objectAt(7))
            assertFailsWith<IllegalArgumentException> { file.decode(file.columns[0], listOf(chunk.copyOfRange(from, chunk.size)), null, coded) }
        }
    }

    @Test
    fun noRows() {
        val frame = open(ByteArraySink().also { columnStoreOf("t" to dataColumnOf(String::class, emptyList<String>())).writeParquet(it) }.toByteArray())
        assertEquals(0, frame.rowCount)
        assertEquals(0, frame.columnSlice("t")!!.column.size)
    }
}
