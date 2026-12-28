/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.molap.dataframe.DataFrame
import org.molap.datetime.DateTimeTz
import kotlin.reflect.KClass
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * A data frame as an Apache Arrow IPC stream (https://arrow.apache.org/docs/format/Columnar.html#ipc-streaming-format),
 * written in Kotlin alone, on every platform, rather than with the Java library of Arrow, its memory allocator and
 * Netty: the Export Data of the applications, on the desktop and in the browser.
 *
 * One record batch with every row. The columns by their class: the integers as signed integers of their width, the
 * floating point numbers, the booleans, the dates (`LocalDate`) as days, the times (`LocalDateTime` without a time
 * zone, `Instant` and `DateTimeTz` in UTC) as timestamps in milliseconds, anything else as its text (UTF-8). Every
 * column is nullable; a value of another class than its column's is written as its text in a text column, as a number
 * converted in a numerical one, null otherwise.
 *
 * @author Luc Girardin
 */
object ArrowStreamExport {
    /** The extension of the files, without the point. */
    const val EXTENSION = "arrow"

    /** The media type of the stream format, as IANA registered it. */
    const val MIME_TYPE = "application/vnd.apache.arrow.stream"

    /** [rows] of [dataFrame] (all of them by default) as an Arrow stream. */
    fun <R, C, V> write(dataFrame: DataFrame<R, C, V>, rows: Iterable<R> = dataFrame.rows()): ByteArray {
        val rowList = rows.toList()
        val columns = dataFrame.columns().map { column ->
            val kind = kindOf(dataFrame.getColumnClass(column))
            ArrowColumn(column.toString(), kind, rowList.map { dataFrame.getValueAt(it, column) })
        }
        val out = Bytes()
        message(out, schema(columns), ByteArray(0))
        val body = Bytes()
        val nodes = Bytes()
        val buffers = Bytes()
        for (column in columns) column.writeTo(body, nodes, buffers)
        message(out, recordBatch(rowList.size, nodes.toByteArray(), buffers.toByteArray(), body.size.toLong()), body.toByteArray())
        // The end of the stream
        out.int(-1)
        out.int(0)
        return out.toByteArray()
    }

    /** An encapsulated message: its metadata (a FlatBuffer, padded to 8 bytes) after its continuation and length, then its body. */
    private fun message(out: Bytes, metadata: ByteArray, body: ByteArray) {
        val padded = (metadata.size + 7) / 8 * 8
        out.int(-1)
        out.int(padded)
        out.bytes(metadata)
        out.zeros(padded - metadata.size)
        out.bytes(body)
    }

    private const val METADATA_V5: Long = 4
    private const val HEADER_SCHEMA: Long = 1
    private const val HEADER_RECORD_BATCH: Long = 3

    private fun schema(columns: List<ArrowColumn>): ByteArray {
        val fields = columns.map { column ->
            FbTable(
                FbString(column.name).ref(),
                Scalar(1, 1), // nullable
                Scalar(1, column.kind.typeId.toLong()),
                column.kind.type().ref(),
                null, // dictionary
                FbRefs(emptyList()).ref(), // children
            )
        }
        val schema = FbTable(Scalar(2, 0), FbRefs(fields).ref()) // little endian
        return FlatBuffers.serialize(FbTable(Scalar(2, METADATA_V5), Scalar(1, HEADER_SCHEMA), schema.ref(), Scalar(8, 0)))
    }

    private fun recordBatch(length: Int, nodes: ByteArray, buffers: ByteArray, bodyLength: Long): ByteArray {
        val batch = FbTable(Scalar(8, length.toLong()), FbStructs(16, nodes).ref(), FbStructs(16, buffers).ref())
        return FlatBuffers.serialize(FbTable(Scalar(2, METADATA_V5), Scalar(1, HEADER_RECORD_BATCH), batch.ref(), Scalar(8, bodyLength)))
    }

    @OptIn(ExperimentalTime::class)
    private fun kindOf(type: KClass<*>): Kind = when (type) {
        Byte::class -> Kind.INT8
        Short::class -> Kind.INT16
        Int::class -> Kind.INT32
        Long::class -> Kind.INT64
        Float::class -> Kind.FLOAT
        Double::class, Number::class -> Kind.DOUBLE
        Boolean::class -> Kind.BOOL
        LocalDate::class -> Kind.DATE
        LocalDateTime::class -> Kind.TIMESTAMP
        Instant::class, DateTimeTz::class -> Kind.TIMESTAMP_UTC
        else -> Kind.UTF8
    }

    /** The kinds of columns written, with the id of their type in the union Type of Schema.fbs and its table. */
    private enum class Kind(val typeId: Int, val width: Int) {
        INT8(2, 1), INT16(2, 2), INT32(2, 4), INT64(2, 8), FLOAT(3, 4), DOUBLE(3, 8), BOOL(6, 0), DATE(8, 4),
        TIMESTAMP(10, 8), TIMESTAMP_UTC(10, 8), UTF8(5, 0);

        fun type(): FbTable = when (this) {
            INT8, INT16, INT32, INT64 -> FbTable(Scalar(4, width * 8L), Scalar(1, 1)) // bitWidth, signed
            FLOAT -> FbTable(Scalar(2, 1)) // SINGLE
            DOUBLE -> FbTable(Scalar(2, 2)) // DOUBLE
            BOOL, UTF8 -> FbTable()
            DATE -> FbTable(Scalar(2, 0)) // DAY, written although the default of the schema is MILLISECOND
            TIMESTAMP -> FbTable(Scalar(2, 1)) // MILLISECOND, no time zone
            TIMESTAMP_UTC -> FbTable(Scalar(2, 1), FbString("UTC").ref())
        }
    }

    /** A column to write: its values, converted to the representation of [kind] (null when they cannot be). */
    private class ArrowColumn(val name: String, val kind: Kind, values: List<Any?>) {
        @OptIn(ExperimentalTime::class)
        val values: List<Any?> = values.map { value ->
            if (value == null) return@map null
            when (kind) {
                Kind.INT8, Kind.INT16, Kind.INT32, Kind.INT64 -> (value as? Number)?.toLong()
                Kind.FLOAT, Kind.DOUBLE -> (value as? Number)?.toDouble()
                Kind.BOOL -> value as? Boolean
                Kind.DATE -> (value as? LocalDate)?.toEpochDays()
                Kind.TIMESTAMP -> (value as? LocalDateTime)?.toInstant(TimeZone.UTC)?.toEpochMilliseconds()
                Kind.TIMESTAMP_UTC -> when (value) {
                    is Instant -> value.toEpochMilliseconds()
                    is DateTimeTz -> value.datetime.toEpochMilliseconds()
                    else -> null
                }
                Kind.UTF8 -> value.toString()
            }
        }

        /** Writes its buffers into [body] and their places into [buffers], its length and nulls into [nodes]. */
        fun writeTo(body: Bytes, nodes: Bytes, buffers: Bytes) {
            val n = values.size
            val nulls = values.count { it == null }
            nodes.long(n.toLong())
            nodes.long(nulls.toLong())
            fun buffer(write: Bytes.() -> Unit) {
                val start = body.size
                body.write()
                buffers.long(start.toLong())
                buffers.long((body.size - start).toLong())
                body.zeros((8 - body.size % 8) % 8)
            }
            fun bitmap(set: (Any?) -> Boolean) = ByteArray((n + 7) / 8).also { bits ->
                values.forEachIndexed { i, v -> if (set(v)) bits[i / 8] = (bits[i / 8].toInt() or (1 shl (i % 8))).toByte() }
            }
            // The validity: none when no value is null
            buffer { if (nulls > 0) bytes(bitmap { it != null }) }
            when (kind) {
                Kind.BOOL -> buffer { bytes(bitmap { it == true }) }
                Kind.UTF8 -> {
                    val encoded = values.map { (it as String?)?.encodeToByteArray() ?: ByteArray(0) }
                    buffer {
                        var offset = 0
                        int(0)
                        for (e in encoded) {
                            offset += e.size
                            int(offset)
                        }
                    }
                    buffer { for (e in encoded) bytes(e) }
                }
                Kind.FLOAT, Kind.DOUBLE -> buffer {
                    for (v in values) {
                        val d = v as Double? ?: 0.0
                        if (kind == Kind.FLOAT) int(d.toFloat().toRawBits()) else long(d.toRawBits())
                    }
                }
                else -> buffer {
                    for (v in values) {
                        val l = v as Long? ?: 0L
                        when (kind.width) {
                            1 -> byte(l.toInt())
                            2 -> short(l.toInt())
                            4 -> int(l.toInt())
                            else -> long(l)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Little-endian bytes, as Arrow and FlatBuffers write them.
 *
 * @author Luc Girardin
 */
internal class Bytes {
    private var data = ByteArray(256)
    var size = 0
        private set

    private fun ensure(more: Int) {
        if (size + more > data.size) data = data.copyOf(maxOf(data.size * 2, size + more))
    }

    fun byte(v: Int) {
        ensure(1)
        data[size++] = v.toByte()
    }

    fun short(v: Int) {
        byte(v)
        byte(v shr 8)
    }

    fun int(v: Int) {
        for (i in 0 until 4) byte(v shr (8 * i))
    }

    fun long(v: Long) {
        for (i in 0 until 8) byte((v shr (8 * i)).toInt())
    }

    fun bytes(b: ByteArray) {
        ensure(b.size)
        b.copyInto(data, size)
        size += b.size
    }

    fun zeros(n: Int) = repeat(n) { byte(0) }

    fun align(n: Int) = zeros((n - size % n) % n)

    fun setShort(at: Int, v: Int) {
        data[at] = v.toByte()
        data[at + 1] = (v shr 8).toByte()
    }

    fun setInt(at: Int, v: Int) {
        for (i in 0 until 4) data[at + i] = (v shr (8 * i)).toByte()
    }

    fun toByteArray(): ByteArray = data.copyOf(size)
}

/**
 * What a FlatBuffer holds: tables, strings, vectors of tables and vectors of structs.
 *
 * @author Luc Girardin
 */
internal sealed class Fb {
    fun ref() = Ref(this)
}

/**
 * A table, its fields by their id (null when absent).
 *
 * @author Luc Girardin
 */
internal class FbTable(vararg val fields: Slot?) : Fb()

/**
 * A string.
 *
 * @author Luc Girardin
 */
internal class FbString(val text: String) : Fb()

/**
 * A vector of offsets to the [items].
 *
 * @author Luc Girardin
 */
internal class FbRefs(val items: List<Fb>) : Fb()

/**
 * A vector of structs of [elementSize] bytes (aligned on 8 bytes), already encoded.
 *
 * @author Luc Girardin
 */
internal class FbStructs(val elementSize: Int, val data: ByteArray) : Fb()

/**
 * The value of a field of a table, of [size] bytes.
 *
 * @author Luc Girardin
 */
internal sealed class Slot {
    abstract val size: Int
}

/**
 * A scalar of [size] bytes.
 *
 * @author Luc Girardin
 */
internal class Scalar(override val size: Int, val bits: Long) : Slot()

/**
 * An offset to another object.
 *
 * @author Luc Girardin
 */
internal class Ref(val target: Fb) : Slot() {
    override val size: Int get() = 4
}

/**
 * Serializes FlatBuffers front to back: each object after the one referring to it (breadth first), as the offsets
 * (unsigned) point forward, each vtable right before its table. Every field present is written, its default too.
 *
 * @author Luc Girardin
 */
internal object FlatBuffers {
    fun serialize(root: FbTable): ByteArray {
        val out = Bytes()
        val queue = ArrayDeque<Pair<Fb, Int>>()
        out.int(0)
        queue.add(root to 0)
        while (queue.isNotEmpty()) {
            val (fb, at) = queue.removeFirst()
            val position = place(out, fb, queue)
            out.setInt(at, position - at)
        }
        out.align(8)
        return out.toByteArray()
    }

    private fun place(out: Bytes, fb: Fb, queue: ArrayDeque<Pair<Fb, Int>>): Int = when (fb) {
        is FbString -> {
            out.align(4)
            val position = out.size
            val bytes = fb.text.encodeToByteArray()
            out.int(bytes.size)
            out.bytes(bytes)
            out.byte(0)
            position
        }
        is FbRefs -> {
            out.align(4)
            val position = out.size
            out.int(fb.items.size)
            for (item in fb.items) {
                queue.add(item to out.size)
                out.int(0)
            }
            position
        }
        is FbStructs -> {
            // The elements aligned on 8 bytes, after the length
            while ((out.size + 4) % 8 != 0) out.byte(0)
            val position = out.size
            out.int(fb.data.size / fb.elementSize)
            out.bytes(fb.data)
            position
        }
        is FbTable -> {
            out.align(2)
            val vtable = out.size
            out.short(4 + 2 * fb.fields.size)
            out.short(0) // the size of the table, set below
            repeat(fb.fields.size) { out.short(0) }
            // The table where its 8-byte fields, after its offset to the vtable, are aligned
            while (out.size % 8 != 4) out.byte(0)
            val table = out.size
            out.int(table - vtable)
            val present = fb.fields.withIndex().filter { it.value != null }.sortedByDescending { it.value!!.size }
            for ((id, slot) in present) {
                slot!!
                out.align(slot.size)
                out.setShort(vtable + 4 + 2 * id, out.size - table)
                when (slot) {
                    is Scalar -> when (slot.size) {
                        1 -> out.byte(slot.bits.toInt())
                        2 -> out.short(slot.bits.toInt())
                        4 -> out.int(slot.bits.toInt())
                        else -> out.long(slot.bits)
                    }
                    is Ref -> {
                        queue.add(slot.target to out.size)
                        out.int(0)
                    }
                }
            }
            out.setShort(vtable + 2, out.size - table)
            table
        }
    }
}
