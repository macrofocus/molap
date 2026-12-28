/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.TestTools
import org.molap.dataframe.DataFrame
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Files written by pyarrow in the layouts the reader decodes in parallel, read back cell by cell: the pages of a chunk
 * at their rows, with nulls in some pages and not in others (the rows with a value marked across pages and row groups),
 * pages of version 1 and 2, dictionaries that fill up and go on PLAIN, and pages of more than 131,072 dictionary indices
 * decoded in slices (long runs of one value and bit-packed runs; max_rows_per_page raised, pyarrow keeping pages to
 * 20,000 rows by default), with several codecs.
 */
class ParallelReadTest {
    private val n = 300_000

    private fun category(i: Int): String? = when {
        i % 13 == 0 -> null
        i in 100_000 until 180_000 -> "same"
        else -> "c${(i * 7919L) % 1000}"
    }

    private fun big(i: Int): Long? = if (i % 50_000 < 10) null else i * 3L
    private fun value(i: Int): Double = i * 0.25
    private fun flag(i: Int): Boolean? = if (i >= 250_000 && i % 7 == 0) null else i % 3 == 0

    private val script = """
        import pyarrow as pa, pyarrow.parquet as pq, sys
        n = $n
        def category(i):
            if i % 13 == 0: return None
            if 100000 <= i < 180000: return "same"
            return "c%d" % ((i * 7919) % 1000)
        t = pa.table({
            "category": pa.array([category(i) for i in range(n)], pa.string()),
            "big": pa.array([None if i % 50000 < 10 else i * 3 for i in range(n)], pa.int64()),
            "value": pa.array([i * 0.25 for i in range(n)], pa.float64()),
            "flag": pa.array([None if i >= 250000 and i % 7 == 0 else i % 3 == 0 for i in range(n)], pa.bool_()),
        })
        out = sys.argv[1]
        variants = {
            "v1-snappy-large-pages": dict(compression="snappy", data_page_size=64 << 20, max_rows_per_page=1 << 20, row_group_size=200000),
            "v2-zstd-large-pages": dict(compression="zstd", data_page_size=64 << 20, max_rows_per_page=1 << 20, data_page_version="2.0", row_group_size=200000),
            "v1-small-pages-small-dictionary": dict(compression="snappy", data_page_size=4096, dictionary_pagesize_limit=4096, row_group_size=70000),
            "v2-uncompressed-small-pages": dict(compression="none", data_page_size=8192, data_page_version="2.0", row_group_size=n),
        }
        for name, options in variants.items():
            pq.write_table(t, "%s/%s.parquet" % (out, name), **options)
        print("ok")
    """.trimIndent()

    @Test
    fun readsWhatPyarrowWrites() {
        val python = TestTools.requirePyarrow()
        val dir = kotlin.io.path.createTempDirectory("molap-parallel-").toFile()
        try {
            val process = ProcessBuilder(python, "-I", "-c", script, dir.path).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertTrue(process.waitFor(120, TimeUnit.SECONDS) && process.exitValue() == 0, "pyarrow failed: $output")
            val files = dir.listFiles()!!.filter { it.name.endsWith(".parquet") }.sortedBy { it.name }
            assertEquals(4, files.size)
            for (file in files) {
                val frame = DataFrame.readParquet(file)
                val name = file.name
                assertEquals(n, frame.rowCount, name)
                for (i in 0 until n) {
                    val row = frame.getRowKey(i)
                    assertEquals(category(i), frame.getValueAt(row, "category"), "$name, category of row $i")
                    assertEquals(big(i), frame.getValueAt(row, "big"), "$name, big of row $i")
                    assertEquals(value(i), frame.getValueAt(row, "value"), "$name, value of row $i")
                    assertEquals(flag(i), frame.getValueAt(row, "flag"), "$name, flag of row $i")
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
