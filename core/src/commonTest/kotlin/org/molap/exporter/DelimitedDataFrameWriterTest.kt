/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.columnStoreOf
import org.molap.csv.toCsv
import org.molap.dataframe.dataFrameOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DelimitedDataFrameWriterTest {
    private fun csv(vararg values: Any?): String {
        val sb = StringBuilder()
        DataFrameExporter.export(dataFrameOf("a\rb", "c")(*values), DelimitedDataFrameWriter(StringDataFrameOutput(sb), ",", "\n"))
        return sb.toString()
    }

    /** A lone carriage return is quoted, as a line feed is, in the names and in the values. */
    @Test
    fun quotesALoneCarriageReturn() {
        assertEquals("\"a\rb\",c\n\"x\ry\",\"p\nq\"\nplain,1\n", csv("x\ry", "p\nq", "plain", "1"))
    }

    /** The output is closed when writing fails. */
    @Test
    fun closesTheOutputWhenWritingFails() {
        var closed = false
        val failing = object : DataFrameOutput {
            override fun write(value: String) = throw IllegalStateException("disk full")
            override fun close() { closed = true }
        }
        assertFailsWith<IllegalStateException> {
            DataFrameExporter.export(dataFrameOf("a")("x"), DelimitedDataFrameWriter(failing, ",", "\n"))
        }
        assertTrue(closed)
    }

    /** An array by all its elements, as a list, wherever it is; bytes in hexadecimal: by class and address before. */
    @Test
    fun arraysByTheirElements() {
        val long = IntArray(150) { it }
        val values = listOf<Any?>(arrayOf("a", null, "b"), doubleArrayOf(0.5, 2.0), listOf(intArrayOf(1, 2), 3), mapOf("k" to arrayOf(1)), byteArrayOf(1, -1), long)
        val texts = listOf("\"[a, null, b]\"", "\"[0.5, 2.0]\"", "\"[[1, 2], 3]\"", "{k=[1]}", "01ff", "\"${long.toList()}\"")
            .map { if (listOf(2.0).toString() == "[2]") it.replace("2.0", "2") else it }
        val frame = columnStoreOf("v" to dataColumnOf(Any::class, values))
        val expected = (listOf("v") + texts).joinToString("") { "$it\n" }
        val sb = StringBuilder()
        DataFrameExporter.export(frame, DelimitedDataFrameWriter(StringDataFrameOutput(sb), ",", "\n"))
        assertEquals(expected, sb.toString())
        assertEquals(expected, frame.toCsv())
    }
}
