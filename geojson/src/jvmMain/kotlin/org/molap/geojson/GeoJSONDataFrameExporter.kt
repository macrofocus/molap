/*
 * Copyright (c) 2021 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geojson

import org.molap.dataframe.DataFrame
import org.molap.exporter.DataFrameExporter
import org.molap.exporter.DataFrameWriter
import java.io.OutputStreamWriter
import java.io.StringWriter

/**
 * Writes a data frame as GeoJSON, to a string or to a file, through a [GeoJSONDataFrameWriter].
 *
 * @author Luc Girardin
 */
object GeoJSONDataFrameExporter {
    /** The rows as a GeoJSON text, without a byte order mark, which JSON does not allow (RFC 8259, section 8.1). */
    fun <R,C,V> exportGeoJSON(dataFrame: DataFrame<R, C, V>): String {
        val newLine = "\n"
        val stringWriter = StringWriter()
        val writer: DataFrameWriter = GeoJSONDataFrameWriter(stringWriter, newLine)
        DataFrameExporter.export(dataFrame, writer)
        return stringWriter.toString()
    }

    /** Writes the rows as a GeoJSON text to the [outputStreamWriter], to be one of UTF-8 as GeoJSON is, and closes it. */
    fun <R,C,V> exportGeoJSON(dataFrame: DataFrame<R, C, V>, outputStreamWriter: OutputStreamWriter) {
        val newLine = "\n"
        val writer: DataFrameWriter = GeoJSONDataFrameWriter(outputStreamWriter, newLine)
        DataFrameExporter.export(dataFrame, writer)
    }
}