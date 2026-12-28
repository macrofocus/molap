/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import org.molap.exporter.DelimitedDataFrameWriter
import kotlinx.io.Sink
import org.molap.dataframe.BooleanColumn
import org.molap.dataframe.ColumnSlice
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.InternalMolapApi
import org.molap.dataframe.columnSlice
import org.molap.dataframe.mapInParallel
import org.molap.dataframe.parallelProcessors
import org.molap.dataframe.readValues

/**
 * Writes the data frame as delimited text (RFC 4180 CSV, or tab-delimited with [delimiter] = '\t') to [sink], as
 * [readCsv] reads it: the names of the columns, then a record per row; null an empty field, an empty text quoted, the
 * texts holding the delimiter, a quote or a line break quoted. The columns held in memory (a column store, the views
 * made of one) read without boxing: numbers written from their arrays, the texts of a dictionary escaped once each.
 * Written in blocks of rows, formatted in parallel on the JVM and natively, streamed to the sink block after block.
 */
fun DataFrame<*, *, *>.writeCsv(sink: Sink, delimiter: Char = ',') {
    // each block encoded to UTF-8 by the thread that formatted it: by the sink, the writing thread alone encoded them
    writeCsvText(delimiter, { it }, copies = false) { text -> text.utf8 { bytes, size -> sink.write(bytes, 0, size) } }
    sink.flush()
}

/**
 * Gives [write] the data frame as delimited text in UTF-8 (see [writeCsv]) in pieces, in order: the first bytes of an
 * array, and their number. The array is used again once [write] has returned. For the C library, which writes the pieces
 * to a file without the copy of a Sink.
 */
@InternalMolapApi
fun DataFrame<*, *, *>.writeCsvPieces(delimiter: Char = ',', write: (ByteArray, Int) -> Unit) =
    writeCsvText(delimiter, { it }, copies = false) { it.utf8(write) }

/** The data frame as delimited text (see [writeCsv]). */
fun DataFrame<*, *, *>.toCsv(delimiter: Char = ','): String {
    val text = StringBuilder()
    // a String appended, made by the thread that formatted the block: Kotlin/Native appends a CharSequence char by char,
    // each read through a bounds check
    var pieces = 0
    writeCsvText(delimiter, { it.toString() }, copies = true) {
        text.append(it)
        // the names and the first block: room for all, with a tenth more, rather than copied each time it grows
        if (++pieces == 2) text.ensureCapacity((text.length * 1.1 * rowCount / minOf(BLOCK_ROWS, rowCount)).toInt())
    }
    return text.toString()
}

/** The rows of a block, formatted by one thread, and the blocks formatted at once at least. */
private const val BLOCK_ROWS = 4096
private const val BLOCKS_AT_ONCE = 32

/**
 * Gives [out] the text of the data frame (see [writeCsv]) in pieces, in order, each made of a text by [piece] on the
 * thread that formatted it: a copy ([copies]), or the text itself, used again once [out] has returned.
 */
private fun <T> DataFrame<*, *, *>.writeCsvText(delimiter: Char, piece: (CsvText) -> T, copies: Boolean, out: (T) -> Unit) {
    @Suppress("UNCHECKED_CAST")
    val frame = this as DataFrame<*, Any?, *>
    val columns = frame.columns().toList()
    val writers = columns.map { fieldWriter(frame, it, delimiter) }
    val head = CsvText(256)
    columns.forEachIndexed { c, column ->
        if (c > 0) head.append(delimiter)
        head.append(CsvField(escape(frame.getColumnName(column) ?: column.toString(), delimiter)))
    }
    head.append('\n')
    out(piece(head))
    val n = frame.rowCount
    val blocks = (n + BLOCK_ROWS - 1) / BLOCK_ROWS
    val atOnce = minOf(blocks, maxOf(BLOCKS_AT_ONCE, 2 * parallelProcessors))
    fun block(k: Int, into: CsvText) {
        into.clear()
        for (r in k * BLOCK_ROWS until minOf(n, (k + 1) * BLOCK_ROWS)) {
            for (c in writers.indices) {
                if (c > 0) into.append(delimiter)
                writers[c].write(r, into)
            }
            into.append('\n')
        }
    }
    // The pieces of the blocks formatted before, given while the next are formatted: their texts taken in turns
    var pieces = emptyList<T>()
    var formatted = emptyList<CsvText>()
    var spare = emptyList<CsvText>()
    var from = 0
    while (from < blocks || pieces.isNotEmpty()) {
        val count = minOf(atOnce, blocks - from)
        val texts = List(count) { spare.getOrNull(it) ?: CsvText(BLOCK_ROWS * (8 * writers.size + 1)) }
        val first = from
        val before = pieces
        // the first element, run by the calling thread on the JVM, writes: the sink may belong to it
        val made = (-1 until count).toList().mapInParallel { k ->
            if (k < 0) { before.forEach(out); null } else texts[k].let { block(first + k, it); piece(it) }
        }
        @Suppress("UNCHECKED_CAST")
        pieces = made.subList(1, made.size) as List<T>
        spare = if (copies) texts else formatted
        formatted = texts
        from += count
    }
}

private fun interface FieldWriter {
    fun write(row: Int, into: CsvText)
}

private fun fieldWriter(frame: DataFrame<*, Any?, *>, column: Any?, delimiter: Char): FieldWriter {
    val slice: ColumnSlice? = frame.columnSlice(column)
    if (slice != null) {
        val c = slice.column
        when (c) {
            is DoubleColumn -> return FieldWriter { r, into ->
                val a = slice.address(r)
                if (a >= 0 && !c.isNull(a)) into.appendDouble(c.values[a])
            }
            is IntColumn -> return FieldWriter { r, into ->
                val a = slice.address(r)
                if (a >= 0 && !c.isNull(a)) into.appendInt(c.values[a])
            }
            is LongColumn -> return FieldWriter { r, into ->
                val a = slice.address(r)
                if (a >= 0 && !c.isNull(a)) into.appendLong(c.values[a])
            }
            is BooleanColumn -> return FieldWriter { r, into ->
                val a = slice.address(r)
                if (a >= 0 && !c.isNull(a)) into.appendBoolean(c.values[a])
            }
            is DictionaryColumn<*> -> {
                val escaped = Array(c.dictionary.size) { CsvField(escape(c.dictionary[it].toString(), delimiter)) }
                return FieldWriter { r, into ->
                    val a = slice.address(r)
                    val code = if (a < 0) -1 else c.codes[a]
                    if (code >= 0) into.append(escaped[code])
                }
            }
            else -> {}
        }
    }
    val values = frame.readValues(column)
    return FieldWriter { r, into -> values[r]?.let { into.append(CsvField(escape(DelimitedDataFrameWriter.valueToString(it), delimiter))) } }
}

/** The text as a field: quoted if empty or holding the delimiter, a quote or a line break, its quotes doubled. */
private fun escape(text: String, delimiter: Char): String {
    if (text.isEmpty()) return "\"\""
    var plain = true
    for (ch in text) if (ch == delimiter || ch == '"' || ch == '\n' || ch == '\r') { plain = false; break }
    return if (plain) text else "\"" + text.replace("\"", "\"\"") + "\""
}
