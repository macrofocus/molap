/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.FileSink
import org.molap.io.FileSource
import org.molap.io.runNow
import java.io.File
import kotlin.test.Test

/**
 * The Parquet files of a directory (PARQUET_REWRITE_DIR) written again into PARQUET_REWRITE_OUT, row group by row
 * group with their columns and footer metadata, with zstd and otherwise the default [ParquetOptions], their sizes
 * printed: how the writer's defaults do on the files of others (such as those of a geopandas
 * pipeline). Skipped without the variables.
 */
class ParquetRewriteBenchmark {
    @Test
    fun rewrite() {
        val dir = System.getenv("PARQUET_REWRITE_DIR")?.let(::File) ?: return
        val out = System.getenv("PARQUET_REWRITE_OUT")?.let(::File) ?: return
        out.mkdirs()
        for (file in dir.listFiles { f -> f.name.endsWith(".parquet") }!!.sortedBy { it.name }) {
            FileSource(file).use { source ->
                val parquet = runNow { ParquetFile.open(source) }
                val columns = parquet.columns
                val specs = columns.map { c -> ColumnSpec(c.name, c.leaf.type!!, c.leaf.logicalType, c.leaf.convertedType, c.leaf.typeLength, c.maxRepetition > 0) }
                val target = File(out, file.name)
                val start = System.nanoTime()
                FileSink(target).use { sink ->
                    val writer = ParquetWriter(sink, specs, ParquetOptions(codec = Codec.ZSTD))
                    for (g in parquet.metadata.rowGroups.indices) {
                        val values = columns.map { c -> runNow { parquet.read(c, groups = listOf(g)) } }
                        writer.writeRowGroup(parquet.metadata.rowGroups[g].numRows.toInt()) { values[it] }
                    }
                    writer.finish(parquet.metadata.keyValueMetadata.orEmpty().associate { it.key to (it.value ?: "") })
                }
                val seconds = (System.nanoTime() - start) / 1e9
                println("${file.name}: ${file.length() / 1e6} MB -> ${target.length() / 1e6} MB (zstd, defaults; ${parquet.metadata.rowGroups.size} row groups) in ${"%.1f".format(seconds)} s")
            }
        }
    }
}
