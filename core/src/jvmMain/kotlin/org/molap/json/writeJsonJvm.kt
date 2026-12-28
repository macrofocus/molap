/*
 * Copyright (c) 2024 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json

import kotlinx.io.Sink
import kotlinx.io.asOutputStream
import org.molap.dataframe.DataFrame
import org.molap.exporter.FileDataFrameExporter
import java.io.File
import java.io.OutputStream

/** Writes the data frame as JSON, an object with the rows in the array `data`, to the [sink]. */
fun <R,C,V> DataFrame<R, C, V>.writeJson(sink: Sink) {
    val outputStream = sink.asOutputStream()
    writeJson(outputStream)
    sink.flush()
}

/** Writes the data frame as a JSON [file], an object with the rows in the array `data`. */
fun <R,C,V> DataFrame<R, C, V>.writeJson(file: File) {
    val outputStream = file.outputStream()
    writeJson(outputStream)
    outputStream.flush()
    outputStream.close()
}

/** Writes the data frame as JSON, an object with the rows in the array `data`, and closes the stream. */
fun <R,C,V> DataFrame<R, C, V>.writeJson(outputStream: OutputStream) {
    FileDataFrameExporter.exportJSon(this, outputStream)
}