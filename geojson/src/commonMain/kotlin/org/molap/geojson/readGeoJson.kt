/*
 * Copyright (c) 2024 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geojson

import kotlinx.io.Source
import kotlinx.io.readString
import org.molap.dataframe.DataFrame

/** Reads a GeoJSON text. */
fun DataFrame.Companion.readGeoJson(json: String): GeoJSONDataFrame {
    return GeoJSONDataFrame(json)
}

/** Reads a GeoJSON text from a [source] read to its end. */
fun DataFrame.Companion.readGeoJson(source: Source): GeoJSONDataFrame {
    return GeoJSONDataFrame(source.readString())
}