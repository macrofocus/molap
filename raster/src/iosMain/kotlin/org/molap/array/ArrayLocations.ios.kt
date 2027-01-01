/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.array

import org.molap.io.ByteArraySource
import org.molap.io.RandomAccessSource
import org.molap.io.httpGet
import org.molap.io.httpUrlOf

/** An address, read whole. */
internal actual suspend fun openGeoTiffSource(location: String): RandomAccessSource {
    require("://" in location) { "Only addresses are read on iOS: $location" }
    val response = httpGet(httpUrlOf(location))
    check(response.status == 200) { "HTTP ${response.status} reading $location" }
    return ByteArraySource(response.body)
}

internal actual suspend fun openNetcdf(location: String): Map<String, ArrayDataset> =
    throw IllegalArgumentException("NetCDF files are read on the JVM only: ${location.substringAfterLast('/')}")
