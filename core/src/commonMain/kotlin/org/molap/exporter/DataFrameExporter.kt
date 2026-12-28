/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import org.molap.dataframe.DataFrame

/**
 * Writes a data frame with a [DataFrameWriter], as delimited text for example.
 *
 * @author Luc Girardin
 */
object DataFrameExporter {
    /** The [dataFrame] as CSV, its column names first. */
    fun <R,C,V> exportCSV(dataFrame: DataFrame<R,C,V>): String {
        return exportDelimited(dataFrame, ",")
    }

    internal fun <R,C,V> exportDelimited(dataFrame: DataFrame<R,C,V>, delimiter: String): String {
        val newLine = "\n"
        val sb = StringBuilder("\ufeff")
        val writer: DataFrameWriter = DelimitedDataFrameWriter(StringDataFrameOutput(sb), delimiter, newLine)
        export(dataFrame, writer)
        return sb.toString()
    }

    /** Writes the [dataFrame] with the [writer], and closes it. */
    fun <R,C,V> export(dataFrame: DataFrame<R,C,V>, writer: DataFrameWriter) {
        val export = DelimitedDataFrameExport(writer)
        try {
            export.write(dataFrame)
        } finally {
            // the stream closed also when writing fails
            export.close()
        }
    }
}
