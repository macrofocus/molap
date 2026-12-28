/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** The CSV written block after block from the columns is that of the texts of the cells, one after the other. */
class WriteCsvTest {
    private val random = Random(5)
    private val texts = listOf("plain", "", "a,b", "a\"b", "a\nb", "Zürich", "東京", "😀", "a;b", " ")

    private fun frame(n: Int, texts: List<String>) = columnStoreOf(
        "d" to dataColumnOf(Double::class, List(n) { if (it % 7 == 3) null else random.nextDouble(-1e9, 1e9) / listOf(1.0, 1e3, 1e14, 1e-9)[it % 4] }),
        "i" to dataColumnOf(Int::class, List(n) { if (it % 11 == 5) null else random.nextInt() ushr (it % 31) }),
        "l" to dataColumnOf(Long::class, List(n) { if (it % 13 == 5) null else random.nextLong() shr (it % 63) }),
        "b" to dataColumnOf(Boolean::class, List(n) { if (it % 5 == 4) null else it % 3 == 0 }),
        "té,xt" to dataColumnOf(String::class, List(n) { if (it % 6 == 5) null else texts[random.nextInt(texts.size)] }),
        "any" to dataColumnOf(Any::class, List(n) { if (it % 2 == 0) it else texts[it % texts.size] }),
    )

    /** The text of a cell: that of a double as the writer has it (DoubleTextTest), not Kotlin/Native's. */
    private fun text(value: Any): String = if (value is Double) CsvText(32).also { it.appendDouble(value) }.toString() else value.toString()

    private fun field(text: String, delimiter: Char): String =
        if (text.isEmpty() || text.any { it == delimiter || it in "\"\n\r" }) "\"" + text.replace("\"", "\"\"") + "\"" else text

    private fun check(n: Int, delimiter: Char, texts: List<String> = this.texts) {
        val frame = frame(n, texts)
        val columns = frame.columns().toList()
        fun line(fields: List<Any?>) = fields.joinToString(delimiter.toString(), postfix = "\n") { it?.let { field(text(it), delimiter) } ?: "" }
        val expected = StringBuilder(line(columns)).also { for (r in 0 until n) it.append(line(columns.map { c -> frame.getValueAt(r, c) })) }.toString()
        assertEquals(expected, frame.toCsv(delimiter), "$n rows")
        val sink = Buffer()
        frame.writeCsv(sink, delimiter)
        assertContentEquals(expected.encodeToByteArray(), sink.readByteArray(), "$n rows in bytes")
    }

    @Test
    fun asCellByCell() {
        // a part of a block, one and more, and several rounds of blocks
        for (n in listOf(0, 1, 4095, 4096, 4097, 20_000)) check(n, ',')
        check(5_000, ';')
        check(450_000, ',')
    }

    /** Half a surrogate pair, which UTF-8 cannot hold, is kept in the text. */
    @Test
    fun halfASurrogatePair() = check(5_000, ',', texts + "half \uD83D pair")
}
