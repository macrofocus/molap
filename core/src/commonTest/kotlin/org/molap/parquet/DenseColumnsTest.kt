/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteArraySink
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals

/** Columns without a null are written from their arrays, the others a level at a time: the same bytes. */
class DenseColumnsTest {
    private fun written(columns: List<Pair<Int, (BooleanArray?) -> ColumnValues>>, rows: Int, options: ParquetOptions, present: BooleanArray?): ByteArray {
        val sink = ByteArraySink()
        val writer = ParquetWriter(sink, columns.mapIndexed { i, (type, _) -> ColumnSpec("c$i", type, if (type == PhysicalType.BYTE_ARRAY) LogicalType.StringType else null) }, options)
        writer.writeRowGroup(rows) { columns[it].second(present) }
        writer.finish()
        return sink.toByteArray()
    }

    @Test
    fun sameBytesWithAndWithoutTheMask() {
        val random = Random(31)
        for (n in listOf(0, 1, 7, 8, 9, 1023, 1025, 5003, 140_000)) {
            val doubles = DoubleArray(n) { random.nextDouble(-1e6, 1e6) }
            val zeros = DoubleArray(n) { if (it % 2 == 0) 0.0 else -0.0 }
            val odd = DoubleArray(n) { when (random.nextInt(50)) { 0 -> Double.NaN; 1 -> Double.POSITIVE_INFINITY; 2 -> Double.NEGATIVE_INFINITY; else -> random.nextDouble() } }
            val nans = DoubleArray(n) { Double.NaN }
            val floats = FloatArray(n) { if (it % 97 == 0) Float.NaN else random.nextFloat() }
            val ints = IntArray(n) { random.nextInt() }
            val few = IntArray(n) { random.nextInt(-5, 100) }
            val longs = LongArray(n) { random.nextLong() }
            val booleans = BooleanArray(n) { random.nextBoolean() }
            val dictionary = List(20) { "value-$it" }
            val codes = IntArray(n) { random.nextInt(20) }
            val strings = Array<Any?>(n) { "text ${random.nextInt()}" }
            val columns = listOf<Pair<Int, (BooleanArray?) -> ColumnValues>>(
                PhysicalType.DOUBLE to { p -> ColumnValues(ValueKind.DOUBLE, n, p, doubles = doubles) },
                PhysicalType.DOUBLE to { p -> ColumnValues(ValueKind.DOUBLE, n, p, doubles = zeros) },
                PhysicalType.DOUBLE to { p -> ColumnValues(ValueKind.DOUBLE, n, p, doubles = odd) },
                PhysicalType.DOUBLE to { p -> ColumnValues(ValueKind.DOUBLE, n, p, doubles = nans) },
                PhysicalType.FLOAT to { p -> ColumnValues(ValueKind.FLOAT, n, p, floats = floats) },
                PhysicalType.INT32 to { p -> ColumnValues(ValueKind.INT, n, p, ints = ints) },
                PhysicalType.INT32 to { p -> ColumnValues(ValueKind.INT, n, p, ints = few) },
                PhysicalType.INT64 to { p -> ColumnValues(ValueKind.LONG, n, p, longs = longs) },
                PhysicalType.BOOLEAN to { p -> ColumnValues(ValueKind.BOOLEAN, n, p, booleans = booleans) },
                PhysicalType.BYTE_ARRAY to { p -> ColumnValues(ValueKind.STRING, n, p, codes = codes, dictionary = dictionary) },
                PhysicalType.BYTE_ARRAY to { p -> ColumnValues(ValueKind.STRING, n, p, objects = strings) },
            )
            for (options in listOf(
                ParquetOptions(codec = Codec.SNAPPY),
                ParquetOptions(codec = Codec.UNCOMPRESSED, dictionary = false, pageSize = 4096),
                ParquetOptions(codec = Codec.UNCOMPRESSED, dictionarySize = 64),
                ParquetOptions(codec = Codec.UNCOMPRESSED, deltaIntegers = true, byteStreamSplit = true),
                ParquetOptions(codec = Codec.UNCOMPRESSED, nanAsNull = true),
            )) assertContentEquals(written(columns, n, options, BooleanArray(n) { true }), written(columns, n, options, null), "$n rows")
        }
    }
}
