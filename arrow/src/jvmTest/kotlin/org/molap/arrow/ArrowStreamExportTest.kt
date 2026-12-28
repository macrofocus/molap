/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.arrow

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import org.apache.arrow.memory.RootAllocator
import org.apache.arrow.vector.BigIntVector
import org.apache.arrow.vector.BitVector
import org.apache.arrow.vector.DateDayVector
import org.apache.arrow.vector.Float4Vector
import org.apache.arrow.vector.Float8Vector
import org.apache.arrow.vector.IntVector
import org.apache.arrow.vector.SmallIntVector
import org.apache.arrow.vector.TimeStampMilliTZVector
import org.apache.arrow.vector.TimeStampMilliVector
import org.apache.arrow.vector.TinyIntVector
import org.apache.arrow.vector.VarCharVector
import org.apache.arrow.vector.ipc.ArrowStreamReader
import org.apache.arrow.vector.types.DateUnit
import org.apache.arrow.vector.types.pojo.ArrowType
import org.molap.dataframe.AppendableDataFrame
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.exporter.ArrowStreamExport
import java.io.ByteArrayInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * The Arrow streams written in Kotlin alone ([ArrowStreamExport]), read back by the
 * Java library of Apache Arrow: every kind of column, the nulls, the texts beyond ASCII.
 */
@OptIn(ExperimentalTime::class)
class ArrowStreamExportTest {
    private val data = AppendableDataFrame(
        listOf(
            "Name" to String::class, "Revenue" to Double::class, "Ratio" to Float::class, "Year" to Int::class,
            "Big" to Long::class, "Small" to Short::class, "Tiny" to Byte::class, "Listed" to Boolean::class,
            "Founded" to LocalDate::class, "Updated" to LocalDateTime::class, "Seen" to Instant::class,
        )
    ).apply {
        append(
            listOf(
                listOf("Zürich AG", 100.5, 0.25f, 2024, 5_000_000_000L, 12.toShort(), 3.toByte(), true, LocalDate(1999, 12, 31), LocalDateTime(2026, 12, 10, 9, 30), Instant.fromEpochMilliseconds(1_700_000_000_000)),
                listOf("北京", null, null, null, null, null, null, null, null, null, null),
                listOf("", -1.0, 1.5f, -7, -1L, (-2).toShort(), (-1).toByte(), false, LocalDate(1970, 1, 1), LocalDateTime(1970, 1, 1, 0, 0), Instant.fromEpochMilliseconds(0)),
            )
        )
    }

    @Test
    fun readByArrow() {
        val bytes = ArrowStreamExport.write(data)
        RootAllocator().use { allocator ->
            ArrowStreamReader(ByteArrayInputStream(bytes), allocator).use { reader ->
                val root = reader.vectorSchemaRoot
                assertEquals(listOf("Name", "Revenue", "Ratio", "Year", "Big", "Small", "Tiny", "Listed", "Founded", "Updated", "Seen"), root.schema.fields.map { it.name })
                assertTrue(reader.loadNextBatch())
                assertEquals(3, root.rowCount)
                val name = root.getVector("Name") as VarCharVector
                assertEquals(listOf("Zürich AG", "北京", ""), (0 until 3).map { String(name.get(it), Charsets.UTF_8) })
                val revenue = root.getVector("Revenue") as Float8Vector
                assertEquals(100.5, revenue.get(0))
                assertTrue(revenue.isNull(1))
                assertEquals(-1.0, revenue.get(2))
                assertEquals(0.25f, (root.getVector("Ratio") as Float4Vector).get(0))
                val year = root.getVector("Year") as IntVector
                assertEquals(2024, year.get(0))
                assertTrue(year.isNull(1))
                assertEquals(-7, year.get(2))
                assertEquals(5_000_000_000L, (root.getVector("Big") as BigIntVector).get(0))
                assertEquals(12.toShort(), (root.getVector("Small") as SmallIntVector).get(0))
                assertEquals((-1).toByte(), (root.getVector("Tiny") as TinyIntVector).get(2))
                val listed = root.getVector("Listed") as BitVector
                assertEquals(listOf(1, null, 0), (0 until 3).map { if (listed.isNull(it)) null else listed.get(it) })
                val founded = root.getVector("Founded") as DateDayVector
                assertEquals(DateUnit.DAY, (founded.field.type as ArrowType.Date).unit)
                assertEquals(LocalDate(1999, 12, 31).toEpochDays().toInt(), founded.get(0))
                assertEquals(0, founded.get(2))
                assertTrue(founded.isNull(1))
                val updated = root.getVector("Updated") as TimeStampMilliVector
                assertEquals(java.time.LocalDateTime.of(2026, 12, 10, 9, 30), updated.getObject(0))
                val seen = root.getVector("Seen") as TimeStampMilliTZVector
                assertEquals("UTC", seen.timeZone)
                assertEquals(1_700_000_000_000, seen.get(0))
                assertTrue(seen.isNull(1))
                assertTrue(!reader.loadNextBatch())
            }
        }
    }

    /** molap's own reader of Arrow, on the Java library, reads it as it was. */
    @Test
    fun readByMolap() {
        val read = ColumnStoreDataFrame.readArrowStream(ByteArrayInputStream(ArrowStreamExport.write(data)))
        assertEquals(3, read.rowCount)
        assertEquals("Zürich AG", read.getValueAt(0, "Name"))
        assertEquals(100.5, read.getValueAt(0, "Revenue"))
        assertNull(read.getValueAt(1, "Revenue"))
        assertEquals(2024, read.getValueAt(0, "Year"))
        assertEquals(false, read.getValueAt(2, "Listed"))
    }

    /** No row: the schema alone and an empty batch. */
    @Test
    fun empty() {
        val bytes = ArrowStreamExport.write(data, emptyList())
        RootAllocator().use { allocator ->
            ArrowStreamReader(ByteArrayInputStream(bytes), allocator).use { reader ->
                assertEquals(11, reader.vectorSchemaRoot.schema.fields.size)
                assertTrue(reader.loadNextBatch())
                assertEquals(0, reader.vectorSchemaRoot.rowCount)
            }
        }
    }
}
