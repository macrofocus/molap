/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteArraySink
import org.molap.io.ByteArraySource
import org.molap.dataframe.ColumnStoreBuilder
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.columnSlice
import org.molap.dataframe.filter
import org.molap.dataframe.readValues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A column store written to Parquet (its columns given unboxed to the writer) and read back: the same values; the
 * columns of the Parquet data frame read as slices (the doubles of the file not copied).
 */
class ColumnStoreParquetTest {
    private val store = ColumnStoreBuilder("name" to String::class, "price" to Double::class, "count" to Int::class, "big" to Long::class, "ok" to Boolean::class)
        .apply { for (i in 0 until 1000) addRow(if (i % 7 == 0) null else "n${i % 5}", if (i % 11 == 0) null else i * 0.5, if (i % 13 == 0) null else i, i * 10_000_000_000L, if (i % 3 == 0) null else i % 2 == 0) }
        .build()

    private fun roundTrip(df: DataFrame<*, String, *>): ParquetDataFrame {
        val bytes = ByteArraySink().also { df.writeParquet(it) }.toByteArray()
        return org.molap.io.runNow { ParquetDataFrame.open(ByteArraySource(bytes)) }
    }

    @Test
    fun writesAndReadsColumns() {
        for (df in listOf<DataFrame<*, String, *>>(store, store.filter { (it["count"] as Int?)?.let { c -> c % 2 == 0 } ?: true })) {
            val back = roundTrip(df)
            for (column in df.columns()) {
                assertEquals(df.getColumnClass(column), back.getColumnClass(column), column)
                assertEquals(df.readValues(column).toList(), back.readValues(column).toList(), column)
            }
            assertTrue(back.columnSlice("price")!!.column is DoubleColumn)
        }
    }
}
