/*
 * Copyright (c) 2024 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import kotlinx.io.Sink
import org.molap.dataframe.DataFrame
import org.molap.exporter.DataFrameExporter
import org.molap.exporter.DelimitedDataFrameWriter
import org.molap.exporter.SinkDataFrameOutput

/** Writes the data frame as CSV, its column names first, and flushes the [sink], which stays open. */
fun <R,C,V> DataFrame<R, C, V>.writeCSV(sink: Sink) {
    val delimiter = ","
    val newLine = "\n"
    DataFrameExporter.export(this, DelimitedDataFrameWriter(SinkDataFrameOutput(sink), delimiter, newLine))
    sink.flush()
}
