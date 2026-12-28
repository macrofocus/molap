/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteArraySink
import org.molap.io.ByteArraySource
import org.molap.io.LittleEndian
import org.molap.io.runNow
import org.molap.dataframe.BooleanColumn
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.columnSlice
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.readValues
import org.molap.dataframe.sortBy
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A column store written as Parquet through its arrays and the codes of its dictionaries (the fast paths of
 * writeParquet) gives the same bytes as the same values written one by one from a data frame of values
 * ([ColumnsDataFrame]): the same dictionaries, pages, statistics and footer. With nulls, NaN and -0.0, strings outside
 * ASCII, several pages and row groups, dictionaries that fill up, and views (sorted rows) of the store.
 */
class ColumnStoreWriteTest {
    private val n = 20_000
    private val words = List(300) { i -> listOf("north", "süd", "東", "west", "😀", "")[i % 6] + "-$i" }

    private val columns = linkedMapOf<String, Pair<KClass<*>, (Int) -> Any?>>(
        "s" to (String::class to { i -> if (i % 17 == 0) null else words[(i * 7919) % words.size] }),
        // many long distinct values, one in three repeated: the dictionary fills up and the chunk goes on PLAIN
        "long" to (String::class to { i -> "a long value number ${if (i % 3 == 0) i % 50 else i} " + "x".repeat(i % 40) }),
        "dense" to (String::class to { i -> words[i % 4] }),
        "d" to (Double::class to { i -> when (i % 11) { 0 -> null; 1 -> Double.NaN; 2 -> -0.0; else -> (i * 0.37) % 100 } }),
        "i" to (Int::class to { i -> (i * 31) % 1000 - 500 }),
        "l" to (Long::class to { i -> if (i % 13 == 0) null else i * 10_000_000_000L }),
        "b" to (Boolean::class to { i -> if (i % 19 == 0) null else i % 3 == 0 }),
    )

    private fun values(): List<List<Any?>> = columns.values.map { (_, f) -> List(n) { f(it) } }

    private fun write(frame: DataFrame<*, *, *>, options: ParquetOptions, rowGroupSize: Long): ByteArray =
        ByteArraySink().also { frame.writeParquet(it, options, rowGroupSize = rowGroupSize) }.toByteArray()

    /**
     * The statistics of each column chunk of the numbers and booleans (combined from those of its pages) are the
     * smallest and largest values of its rows (NaN left out, a zero minimum as -0.0, a zero maximum as +0.0) and the
     * number of its nulls.
     */
    private fun checkStatistics(bytes: ByteArray, frame: DataFrame<*, String, *>, what: String) {
        val file = runNow { ParquetFile.open(ByteArraySource(bytes)) }
        var first = 0
        for ((g, group) in file.metadata.rowGroups.withIndex()) {
            val rows = first until first + group.numRows.toInt()
            for (chunk in group.columns) {
                val column = chunk.metaData!!.pathInSchema.single()
                if (column !in setOf("d", "i", "l", "b")) continue
                val values = frame.readValues(column).slice(rows)
                val statistics = chunk.metaData.statistics!!
                val where = "$what, row group $g, column $column"
                assertEquals(values.count { it == null }.toLong(), statistics.nullCount, "$where: nulls")
                val present = values.filterNotNull().filter { !(it is Double && it.isNaN()) }
                fun decoded(b: ByteArray): Any = when (column) {
                    "d" -> Double.fromBits(LittleEndian.long(b, 0))
                    "i" -> LittleEndian.int(b, 0)
                    "l" -> LittleEndian.long(b, 0)
                    else -> b[0] != 0.toByte()
                }
                @Suppress("UNCHECKED_CAST")
                val sorted = (present as List<Comparable<Any>>).sorted()
                var min: Any = sorted.first()
                var max: Any = sorted.last()
                if (min == 0.0) min = -0.0
                if (max == -0.0) max = 0.0
                assertEquals(min, decoded(statistics.minValue!!), "$where: minimum")
                assertEquals(max, decoded(statistics.maxValue!!), "$where: maximum")
            }
            first += group.numRows.toInt()
        }
    }

    @Test
    fun theSameBytesAsValueByValue() {
        val values = values()
        val store = columnStoreOf(*columns.keys.mapIndexed { c, name -> name to dataColumnOf(columns.getValue(name).first, values[c]) }.toTypedArray())
        // the fast paths are taken: the columns of the store are arrays and dictionaries
        assertTrue(store.columnSlice("s")!!.column is DictionaryColumn<*> && store.columnSlice("d")!!.column is DoubleColumn && store.columnSlice("i")!!.column is IntColumn &&
            store.columnSlice("l")!!.column is LongColumn && store.columnSlice("b")!!.column is BooleanColumn, "the column classes of the store")
        // a view: the rows sorted, read through addresses
        val sorted = store.sortBy("i")
        val variants = listOf(
            "snappy" to ParquetOptions(codec = Codec.SNAPPY),
            "small pages" to ParquetOptions(codec = Codec.UNCOMPRESSED, pageSize = 2048),
            "small dictionaries" to ParquetOptions(codec = Codec.UNCOMPRESSED, dictionarySize = 1024, byteArrayDictionarySize = 4096, pageSize = 4096),
            "no dictionary" to ParquetOptions(codec = Codec.UNCOMPRESSED, dictionary = false),
        )
        for ((frame, what) in listOf(store to "store", sorted to "sorted view")) {
            val byValue = ColumnsDataFrame(columns.keys.toList(), columns.values.map { it.first }, columns.keys.map { frame.readValues(it).asList() })
            for ((name, options) in variants) for (rowGroupSize in listOf(128L shl 20, 100_000L)) {
                val bytes = write(frame, options, rowGroupSize)
                assertContentEquals(write(byValue, options, rowGroupSize), bytes, "$what, $name, row groups of $rowGroupSize bytes")
                checkStatistics(bytes, frame, "$what, $name, row groups of $rowGroupSize bytes")
            }
        }
    }
}
