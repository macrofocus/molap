/*
 * Copyright (c) 2024 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geojson

import org.molap.dataframe.DataFrame
import java.io.File
import java.io.InputStream


/** Reads a GeoJSON [file]. */
fun DataFrame.Companion.readGeoJson(file: File): GeoJSONDataFrame {
    val inputStream = file.inputStream()
    val dataFrame = readGeoJson(inputStream)
    inputStream.close()
    return dataFrame
}

/** Reads a GeoJSON text from a stream, which stays open. */
fun DataFrame.Companion.readGeoJson(inputStream: InputStream): GeoJSONDataFrame {
    return GeoJSONDataFrame(inputStream.bufferedReader().readText())
}