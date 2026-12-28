/*
 * Copyright (c) 2022 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import org.molap.dataframe.DataFrame
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

/**
 * Writes data frames to files as delimited text, and as JSON.
 *
 * @author Luc Girardin
 */
object FileDataFrameExporter {
    /** Writes the [dataFrame] as a CSV [file]. */
    fun <R,C,V> exportCSV(dataFrame: DataFrame<R, C, V>, file: File) {
        return exportDelimited(dataFrame, file, ",")
    }

    /** The rows as a JSON text, `{"data": [...]}`: without a byte order mark, which JSON does not allow (RFC 8259, section 8.1). */
    fun <R,C,V> exportJSon(dataFrame: DataFrame<R, C, V>) : String {
        val newLine = "\n"
        val sb = StringBuilder()
        val output = StringDataFrameOutput(sb)
        val writer: DataFrameWriter = JSONDataFrameWriter(output, newLine)
        DataFrameExporter.export(dataFrame, writer)
        return sb.toString()
    }

    /** Writes the [dataFrame] as a JSON [file]. */
    fun <R,C,V> exportJSon(dataFrame: DataFrame<R, C, V>, file: File) {
        val newLine = "\n"
        val output = OutputStreamWriterDataFrameOutput(
            OutputStreamWriter(
                FileOutputStream(file), StandardCharsets.UTF_8
            )
        )
//        output.write("\ufeff")
        val writer: DataFrameWriter = JSONDataFrameWriter(output, newLine)

        DataFrameExporter.export(dataFrame, writer)
    }

    /** Writes the [dataFrame] as JSON to a stream, and closes it. */
    fun <R,C,V> exportJSon(dataFrame: DataFrame<R, C, V>, os: OutputStream) {
        val newLine = "\n"
        val output = OutputStreamWriterDataFrameOutput(
            OutputStreamWriter(
                os, StandardCharsets.UTF_8
            )
        )
//        output.write("\ufeff")
        val writer: DataFrameWriter = JSONDataFrameWriter(output, newLine)

        DataFrameExporter.export(dataFrame, writer)
    }

    internal fun <R,C,V> exportDelimited(dataFrame: DataFrame<R,C,V>, file: File, delimiter: String) {
        val newLine = "\n"
        val output = OutputStreamWriterDataFrameOutput(
            OutputStreamWriter(
                FileOutputStream(file), StandardCharsets.UTF_8
            )
        )
        output.write("\ufeff")
        val writer: DataFrameWriter = DelimitedDataFrameWriter(output, delimiter, newLine)

        DataFrameExporter.export(dataFrame, writer)
    }
}