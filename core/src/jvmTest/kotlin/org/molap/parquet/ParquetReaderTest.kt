/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteArraySource
import org.molap.io.runNow
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Reads the files written by pyarrow (src/jvmTest/resources/parquet, by its generate.py): every codec,
 * data pages v1 and v2, dictionary, PLAIN, DELTA_* and BYTE_STREAM_SPLIT encodings, row groups and pages of 500 rows
 * and 1 KB, the usual logical types, nulls and lists.
 */
class ParquetReaderTest {
    private val files = File(javaClass.getResource("/parquet")!!.toURI()).listFiles()!!.filter { it.name.endsWith(".parquet") }.sortedBy { it.name }

    private val n = 1200

    @Test
    fun readsAllTheVariants() {
        assertTrue(files.size >= 11)
        val failures = files.mapNotNull { file ->
            try {
                check(file.name, runNow { ParquetDataFrame.open(ByteArraySource(file.readBytes())) })
                null
            } catch (e: Throwable) {
                "${file.name}: $e"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    /**
     * A file of mapshaper 0.7.29 (hyparquet-writer 0.14.0), whose bounding box has whole numbers written as integers
     * rather than doubles, which pyarrow, DuckDB and parquet-java reject: read, its box left out.
     */
    @Test
    fun boundingBoxOfIntegers() {
        val bytes = File(javaClass.getResource("/parquet-other/mapshaper-integer-bbox.parquet")!!.toURI()).readBytes()
        val frame = runNow { ParquetDataFrame.open(ByteArraySource(bytes)) }
        assertEquals(2, frame.rowCount)
        assertEquals(listOf("west", "east"), (0 until 2).map { frame.getValueAt(it, "name") })
        val geometry = frame.getValueAt(1, "geometry") as org.macrofocus.kts.geom.Geometry
        assertEquals(83.25, geometry.envelopeInternal.maxY)
        val statistics = frame.file.metadata.rowGroups[0].columns.first { it.metaData!!.pathInSchema == listOf("geometry") }.metaData!!.geospatialStatistics
        assertEquals(null, statistics?.bbox)
    }

    private fun check(name: String, frame: ParquetDataFrame) {
        assertEquals(n, frame.rowCount, name)
        assertEquals(Int::class, frame.getColumnClass("i32"))
        assertEquals(Instant::class, frame.getColumnClass("ts"))
        assertEquals(LocalDate::class, frame.getColumnClass("d"))
        assertEquals(LocalDateTime::class, frame.getColumnClass("tsn"))
        assertEquals(List::class, frame.getColumnClass("li"))
        assertEquals(Byte::class, frame.getColumnClass("i8"))
        assertEquals(Short::class, frame.getColumnClass("i16"))
        assertEquals(Long::class, frame.getColumnClass("u32"))
        assertEquals(Double::class, frame.getColumnClass("dec"))
        // Nothing read yet: only the footer
        assertTrue(frame.columns().none { frame.isLoaded(it) })
        val cats = listOf("alpha", "beta", "gamma")
        for (i in 0 until n) {
            assertEquals(i * 7 - 1000, frame.getValueAt(i, "i32"), "i32 $i")
            assertEquals(i * 1000000007L, frame.getValueAt(i, "i64"), "i64 $i")
            assertEquals(i / 4.0f, frame.getValueAt(i, "f32"), "f32 $i")
            assertEquals(if (i % 11 == 0) null else i * 0.5 - 3.25, frame.getValueAt(i, "f64"), "f64 $i")
            assertEquals(i % 3 == 0, frame.getValueAt(i, "b"), "b $i")
            assertEquals(if (i % 7 == 0) null else "row$i", frame.getValueAt(i, "s"), "s $i")
            assertEquals(cats[i % 3], frame.getValueAt(i, "cat"), "cat $i")
            assertEquals(LocalDate(2000, 1, 1).toEpochDays() + i, (frame.getValueAt(i, "d") as LocalDate).toEpochDays(), "d $i")
            assertEquals(Instant.fromEpochMilliseconds(1600000000000 + i * 1000L), frame.getValueAt(i, "ts"), "ts $i")
            assertEquals(Instant.fromEpochSeconds((1600000000000 + i) / 1000, ((1600000000000 + i) % 1000) * 1_000_000 + 123_000), frame.getValueAt(i, "tsu"), "tsu $i")
            assertEquals(Instant.fromEpochMilliseconds(1600000000000 + i).toLocalDateTime(TimeZone.UTC), frame.getValueAt(i, "tsn"), "tsn $i")
            assertEquals(i * 1.25, frame.getValueAt(i, "dec") as Double, 1e-9, "dec $i")
            assertEquals(if (i % 13 == 0) null else (i until i + i % 4).toList(), frame.getValueAt(i, "li"), "li $i")
            assertEquals(if (i % 2 == 0) listOf("a$i", null) else listOf("b"), frame.getValueAt(i, "ls"), "ls $i")
            assertContentEquals(byteArrayOf((i % 256).toByte(), (i * 7 % 256).toByte()), frame.getValueAt(i, "bin") as ByteArray, "bin $i")
            assertEquals(((i % 256) - 128).toByte(), frame.getValueAt(i, "i8"), "i8 $i")
            assertEquals((i - 2500).toShort(), frame.getValueAt(i, "i16"), "i16 $i")
            assertEquals(4000000000L + i, frame.getValueAt(i, "u32"), "u32 $i")
        }
        assertTrue(frame.columns().all { frame.isLoaded(it) })
    }
}
