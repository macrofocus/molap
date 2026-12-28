/*
 * Copyright (c) 2024 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import org.molap.dataframe.DataFrame
import org.molap.exporter.DataFrameExporter
import org.molap.exporter.DelimitedDataFrameWriter
import org.molap.exporter.OutputStreamWriterDataFrameOutput
import java.io.File
import java.io.OutputStream
import java.io.OutputStreamWriter

/** Writes the rows as comma-separated text to the [file], in UTF-8 whatever the platform, without a byte order mark. */
fun <R,C,V> DataFrame<R, C, V>.writeCSV(file: File) {
    val outputStream = file.outputStream()
    writeCSV(outputStream)
    outputStream.flush()
    outputStream.close()
}

/** Writes the rows as comma-separated text to the [outputStream], in UTF-8 whatever the platform, without a byte order mark. */
fun <R,C,V> DataFrame<R, C, V>.writeCSV(outputStream: OutputStream) {
    val delimiter = ","
    val newLine = "\n"
    DataFrameExporter.export(this, DelimitedDataFrameWriter(OutputStreamWriterDataFrameOutput(OutputStreamWriter(outputStream, Charsets.UTF_8)), delimiter, newLine))
}