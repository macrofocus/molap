/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteArraySink
import org.molap.io.ByteArraySource
import org.molap.io.runNow
import org.molap.dataframe.ColumnStoreBuilder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The bounds of a column of strings over many pages, with and without a dictionary: those of the chunk are the
 * smallest and largest values in the order of their UTF-8 bytes (the strings are encoded once, for their page), and
 * a value longer than 64 bytes leaves them out.
 */
class StringStatisticsTest {
    private fun chunkStatistics(values: List<String?>, dictionary: Boolean): Statistics {
        val store = ColumnStoreBuilder("s" to String::class).apply { for (v in values) addRow(v) }.build()
        val bytes = ByteArraySink().also { store.writeParquet(it, ParquetOptions(pageSize = 256, dictionary = dictionary)) }.toByteArray()
        val file = runNow { ParquetDataFrame.open(ByteArraySource(bytes)) }.file
        val chunks = file.metadata.rowGroups.single().columns
        return chunks.single().metaData!!.statistics!!
    }

    @Test
    fun boundsOfTheChunk() {
        // Characters of 1 to 4 bytes, the order of UTF-16 differing from that of UTF-8 for U+FFFD and 😀
        val values = (0 until 2000).map { i -> if (i % 9 == 0) null else listOf("m$i", "é$i", "�$i", "😀$i", "A${i % 10}")[i % 5] }
        val encoded = values.filterNotNull().map { it.encodeToByteArray() }
        fun cmp(a: ByteArray, b: ByteArray): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
                if (d != 0) return d
            }
            return a.size - b.size
        }
        val min = encoded.minWithOrNull(::cmp)!!
        val max = encoded.maxWithOrNull(::cmp)!!
        for (dictionary in listOf(false, true)) {
            val statistics = chunkStatistics(values, dictionary)
            assertContentEquals(min, statistics.minValue, "dictionary $dictionary")
            assertContentEquals(max, statistics.maxValue, "dictionary $dictionary")
        }
    }

    @Test
    fun longValuesLeaveTheBoundsOut() {
        val values = (0 until 500).map { i -> if (i == 321) "x".repeat(65) else "v$i" }
        for (dictionary in listOf(false, true)) {
            val statistics = chunkStatistics(values, dictionary)
            assertNull(statistics.minValue)
            assertNull(statistics.maxValue)
            assertTrue((statistics.nullCount ?: 0L) == 0L)
        }
    }
}
