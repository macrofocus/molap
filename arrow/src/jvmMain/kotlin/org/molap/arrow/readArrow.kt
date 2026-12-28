/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.arrow

import org.apache.arrow.memory.RootAllocator
import org.apache.arrow.vector.BigIntVector
import org.apache.arrow.vector.BitVector
import org.apache.arrow.vector.FieldVector
import org.apache.arrow.vector.Float4Vector
import org.apache.arrow.vector.Float8Vector
import org.apache.arrow.vector.IntVector
import org.apache.arrow.vector.SmallIntVector
import org.apache.arrow.vector.TinyIntVector
import org.apache.arrow.vector.UInt1Vector
import org.apache.arrow.vector.UInt2Vector
import org.apache.arrow.vector.UInt4Vector
import org.apache.arrow.vector.UInt8Vector
import org.apache.arrow.vector.VarCharVector
import org.apache.arrow.vector.ipc.ArrowFileReader
import org.apache.arrow.vector.ipc.ArrowReader
import org.apache.arrow.vector.ipc.ArrowStreamReader
import org.apache.arrow.vector.types.FloatingPointPrecision
import org.apache.arrow.vector.types.pojo.ArrowType
import org.apache.arrow.vector.util.ByteArrayReadableSeekableByteChannel
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.NullMask
import org.molap.index.IntegerRangeUniqueIndex
import java.io.File
import java.io.InputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import kotlin.reflect.KClass

/*
 * Arrow IPC read into column stores, after Kotlin DataFrame's readArrowIPC and readArrowFeather: the doubles, ints and
 * longs of the batches copied into unboxed arrays, the strings into dictionaries, the other values as Arrow gives them.
 */

/** The Arrow IPC stream (the streaming format) of [input] as a column store, its rows numbered from 0. */
fun ColumnStoreDataFrame.Companion.readArrowStream(input: InputStream): ColumnStoreDataFrame<Int, String> =
    RootAllocator().use { allocator -> ArrowStreamReader(input, allocator).use { read(it) } }

/** The Arrow IPC file (the random access format, Feather version 2) of [bytes] as a column store. */
fun ColumnStoreDataFrame.Companion.readArrowFile(bytes: ByteArray): ColumnStoreDataFrame<Int, String> =
    RootAllocator().use { allocator -> ArrowFileReader(ByteArrayReadableSeekableByteChannel(bytes), allocator).use { read(it) } }

/** The Arrow IPC file (Feather version 2) [file] as a column store. */
fun ColumnStoreDataFrame.Companion.readFeather(file: File): ColumnStoreDataFrame<Int, String> =
    RootAllocator().use { allocator ->
        FileChannel.open(file.toPath(), StandardOpenOption.READ).use { channel -> ArrowFileReader(channel, allocator).use { read(it) } }
    }

private fun read(reader: ArrowReader): ColumnStoreDataFrame<Int, String> {
    val root = reader.vectorSchemaRoot
    val fields = root.schema.fields
    val columns = fields.map { field -> Accumulator(classOf(field.type)) }
    var rows = 0
    while (reader.loadNextBatch()) {
        val n = root.rowCount
        for ((c, vector) in root.fieldVectors.withIndex()) columns[c].add(vector, n)
        rows += n
    }
    return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, rows - 1), fields.mapIndexed { c, field -> field.name to columns[c].build(rows) })
}

private fun classOf(type: ArrowType): KClass<*> = when (type) {
    is ArrowType.FloatingPoint -> if (type.precision == FloatingPointPrecision.SINGLE) Float::class else Double::class
    // the unsigned ints of 32 bits as Long, as they do not all fit an Int; those of 64 bits as Long as well
    is ArrowType.Int -> if (type.bitWidth == 64 || (type.bitWidth == 32 && !type.isSigned)) Long::class else Int::class
    is ArrowType.Bool -> Boolean::class
    is ArrowType.Utf8, is ArrowType.LargeUtf8 -> String::class
    else -> Any::class
}

/** The values of a column over the batches: doubles, ints and longs unboxed, the others through a builder. */
private class Accumulator(val type: KClass<*>) {
    private var doubles: DoubleArray? = if (type == Double::class) DoubleArray(1024) else null
    private var ints: IntArray? = if (type == Int::class) IntArray(1024) else null
    private var longs: LongArray? = if (type == Long::class) LongArray(1024) else null
    private var nulls = BooleanArray(1024)
    private var size = 0
    private val builder = if (doubles == null && ints == null && longs == null) DataColumnBuilder(type, 1024, lenient = true) else null

    private fun ensure(capacity: Int) {
        if (capacity <= nulls.size) return
        val n = maxOf(capacity, nulls.size * 2)
        doubles = doubles?.copyOf(n)
        ints = ints?.copyOf(n)
        longs = longs?.copyOf(n)
        nulls = nulls.copyOf(n)
    }

    fun add(vector: FieldVector, n: Int) {
        if (builder != null) {
            for (i in 0 until n) {
                builder.add(if (vector.isNull(i)) null else when (vector) {
                    is VarCharVector -> String(vector.get(i), Charsets.UTF_8)
                    is BitVector -> vector.get(i) != 0
                    is Float4Vector -> vector.get(i)
                    else -> vector.getObject(i)?.let { if (it is org.apache.arrow.vector.util.Text) it.toString() else it }
                })
            }
            return
        }
        ensure(size + n)
        for (i in 0 until n) {
            val at = size + i
            if (vector.isNull(i)) {
                nulls[at] = true
                continue
            }
            when (vector) {
                is Float8Vector -> doubles!![at] = vector.get(i)
                is IntVector -> ints!![at] = vector.get(i)
                is SmallIntVector -> ints!![at] = vector.get(i).toInt()
                is TinyIntVector -> ints!![at] = vector.get(i).toInt()
                is BigIntVector -> longs!![at] = vector.get(i)
                is UInt1Vector -> ints!![at] = vector.getValueAsLong(i).toInt()
                is UInt2Vector -> ints!![at] = vector.getValueAsLong(i).toInt()
                is UInt4Vector -> longs!![at] = vector.getValueAsLong(i)
                is UInt8Vector -> longs!![at] = vector.get(i).also {
                    if (it < 0) throw IllegalStateException("Unsigned value ${it.toULong()} of ${vector.name} does not fit a Long")
                }
                else -> throw IllegalStateException("Unexpected vector ${vector::class.simpleName} for $type")
            }
        }
        size += n
    }

    fun build(rows: Int): DataColumn<*> {
        builder?.let { return it.build() }
        val mask = NullMask.of(rows) { nulls[it] }
        doubles?.let { return DoubleColumn(it.copyOf(rows), mask) }
        ints?.let { return IntColumn(it.copyOf(rows), mask) }
        return LongColumn(longs!!.copyOf(rows), mask)
    }
}
