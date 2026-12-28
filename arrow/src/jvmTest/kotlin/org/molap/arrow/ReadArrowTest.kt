/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.arrow

import org.apache.arrow.memory.RootAllocator
import org.apache.arrow.vector.BigIntVector
import org.apache.arrow.vector.BitVector
import org.apache.arrow.vector.Float8Vector
import org.apache.arrow.vector.IntVector
import org.apache.arrow.vector.UInt1Vector
import org.apache.arrow.vector.UInt2Vector
import org.apache.arrow.vector.UInt4Vector
import org.apache.arrow.vector.UInt8Vector
import org.apache.arrow.vector.VarCharVector
import org.apache.arrow.vector.VectorSchemaRoot
import org.apache.arrow.vector.ipc.ArrowFileWriter
import org.apache.arrow.vector.ipc.ArrowStreamWriter
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.readValues
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.channels.Channels
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReadArrowTest {
    /** Two batches of (d: Double, i: Int, l: Long, b: Boolean, s: String), nulls in each column. */
    private fun write(file: Boolean): ByteArray = RootAllocator().use { allocator ->
        val d = Float8Vector("d", allocator)
        val i = IntVector("i", allocator)
        val l = BigIntVector("l", allocator)
        val b = BitVector("b", allocator)
        val s = VarCharVector("s", allocator)
        VectorSchemaRoot.of(d, i, l, b, s).use { root ->
            val out = ByteArrayOutputStream()
            val writer = if (file) ArrowFileWriter(root, null, Channels.newChannel(out)) else ArrowStreamWriter(root, null, out)
            writer.start()
            for (batch in 0 until 2) {
                root.allocateNew()
                for (r in 0 until 3) {
                    val k = batch * 3 + r
                    if (k == 4) { d.setNull(r); i.setNull(r); l.setNull(r); b.setNull(r); s.setNull(r) } else {
                        d.setSafe(r, k + 0.5); i.setSafe(r, k); l.setSafe(r, k * 10_000_000_000L); b.setSafe(r, k % 2); s.setSafe(r, "v${k % 2}".toByteArray())
                    }
                }
                root.rowCount = 3
                writer.writeBatch()
            }
            writer.end()
            writer.close()
            out.toByteArray()
        }
    }

    private fun check(df: ColumnStoreDataFrame<Int, String>) {
        assertEquals(listOf("d", "i", "l", "b", "s"), df.columns().toList())
        assertEquals(6, df.rowCount)
        assertTrue(df.dataColumn("d") is DoubleColumn)
        assertTrue(df.dataColumn("s") is DictionaryColumn<*>)
        assertEquals(listOf(0.5, 1.5, 2.5, 3.5, null, 5.5), df.readValues("d").toList())
        assertEquals(listOf(0, 1, 2, 3, null, 5), df.readValues("i").toList())
        assertEquals(50_000_000_000L, df.getValueAt(5, "l"))
        assertEquals(listOf(false, true, false, true, null, true), df.readValues("b").toList())
        assertEquals(listOf("v0", "v1", "v0", "v1", null, "v1"), df.readValues("s").toList())
    }

    @Test
    fun readsStreamAndFile() {
        check(ColumnStoreDataFrame.readArrowStream(ByteArrayInputStream(write(false))))
        check(ColumnStoreDataFrame.readArrowFile(write(true)))
    }

    /** The unsigned ints read with their values: those of 8 and 16 bits as Int, those of 32 and 64 bits as Long. */
    @Test
    fun readsUnsignedInts() {
        val bytes = RootAllocator().use { allocator ->
            val u1 = UInt1Vector("u1", allocator)
            val u2 = UInt2Vector("u2", allocator)
            val u4 = UInt4Vector("u4", allocator)
            val u8 = UInt8Vector("u8", allocator)
            VectorSchemaRoot.of(u1, u2, u4, u8).use { root ->
                val out = ByteArrayOutputStream()
                val writer = ArrowStreamWriter(root, null, out)
                writer.start()
                root.allocateNew()
                u1.setSafe(0, 255); u2.setSafe(0, 65535); u4.setSafe(0, -1); u8.setSafe(0, Long.MAX_VALUE)
                u1.setSafe(1, 7); u2.setSafe(1, 7); u4.setSafe(1, 7); u8.setSafe(1, 7L)
                u1.setNull(2); u2.setNull(2); u4.setNull(2); u8.setNull(2)
                root.rowCount = 3
                writer.writeBatch()
                writer.end()
                writer.close()
                out.toByteArray()
            }
        }
        val df = ColumnStoreDataFrame.readArrowStream(ByteArrayInputStream(bytes))
        assertTrue(df.dataColumn("u1") is IntColumn)
        assertTrue(df.dataColumn("u2") is IntColumn)
        assertTrue(df.dataColumn("u4") is LongColumn)
        assertTrue(df.dataColumn("u8") is LongColumn)
        assertEquals(listOf(255, 7, null), df.readValues("u1").toList())
        assertEquals(listOf(65535, 7, null), df.readValues("u2").toList())
        assertEquals(listOf(4294967295L, 7L, null), df.readValues("u4").toList())
        assertEquals(listOf(Long.MAX_VALUE, 7L, null), df.readValues("u8").toList())
    }
}
