/*
 * Copyright (c) 2024 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geojson

import kotlinx.io.Sink
import kotlinx.io.asOutputStream
import org.molap.dataframe.DataFrame
import java.io.File
import java.io.OutputStream
import java.io.OutputStreamWriter

/** Writes the data frame as GeoJSON ([GeoJSONDataFrameExporter]), and flushes the [sink]. */
fun <R,C,V> DataFrame<R, C, V>.writeGeoJson(sink: Sink) {
    val outputStream = sink.asOutputStream()
    writeGeoJson(outputStream)
    sink.flush()
}

/** Writes the data frame as a GeoJSON [file] ([GeoJSONDataFrameExporter]). */
fun <R,C,V> DataFrame<R, C, V>.writeGeoJson(file: File) {
    val outputStream = file.outputStream()
    writeGeoJson(outputStream)
    outputStream.flush()
    outputStream.close()
}

/** Writes the data frame as GeoJSON in UTF-8 ([GeoJSONDataFrameExporter]). */
fun <R,C,V> DataFrame<R, C, V>.writeGeoJson(outputStream: OutputStream) {
    // UTF-8 always (RFC 8259, section 8.1), which is not the default before Java 18
    GeoJSONDataFrameExporter.exportGeoJSON(this, OutputStreamWriter(outputStream, Charsets.UTF_8))
}