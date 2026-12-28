/*
 * Copyright (c) 2024 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geojson

import org.molap.json.tree.JsonObject
import org.molap.dataframe.DataFrame

/** Reads a GeoJSON object already parsed. */
fun DataFrame.Companion.readGeoJson(json: JsonObject): GeoJSONDataFrame {
    return GeoJSONDataFrame(json)
}

