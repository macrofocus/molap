/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteArraySource
import org.molap.io.FileSink
import org.molap.io.FileSource
import org.molap.io.OutputStreamSink
import org.molap.io.runNow
import kotlinx.io.Source
import kotlinx.io.readByteArray
import org.molap.dataframe.DataFrame
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Reads the Parquet file [file] whole, every column, then closes it: for the procedures that read data sets (for a
 * data frame whose columns are read when used, see [ParquetDataFrame.open] with a [FileSource]).
 */
fun DataFrame.Companion.readParquet(file: File): DataFrame<Int, String, Any?> = FileSource(file).use { source ->
    runNow { ParquetDataFrame.open(source).also { it.load() } }
}

/** Reads the Parquet file in [inputStream]; its columns are decoded when used. */
fun DataFrame.Companion.readParquet(inputStream: InputStream): DataFrame<Int, String, Any?> =
    runNow { ParquetDataFrame.open(ByteArraySource(inputStream.readBytes())) }

/** Reads the Parquet file in [source]; its columns are decoded when used. */
fun DataFrame.Companion.readParquet(source: Source): DataFrame<Int, String, Any?> =
    runNow { ParquetDataFrame.open(ByteArraySource(source.readByteArray())) }

/** Writes [this] as the Parquet file [file] (see [writeParquet]). */
fun DataFrame<*, *, *>.writeParquet(
    file: File,
    options: ParquetOptions = ParquetOptions(),
    metadata: Map<String, String> = emptyMap(),
    rowGroupSize: Long = 128L shl 20,
) {
    FileSink(file).use { writeParquet(it, options, metadata, rowGroupSize) }
}

/** Writes [this] as a Parquet file to [outputStream], which is not closed (see [writeParquet]). */
fun DataFrame<*, *, *>.writeParquet(outputStream: OutputStream, options: ParquetOptions = ParquetOptions(), metadata: Map<String, String> = emptyMap()) {
    writeParquet(OutputStreamSink(outputStream), options, metadata)
    outputStream.flush()
}
