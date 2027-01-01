/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.array

import org.molap.io.BrowserHttpSource
import org.molap.io.CachedSource
import org.molap.io.RandomAccessSource
import org.molap.io.httpUrlOf

/** An address read by ranges, which must allow the origin of the page (CORS). */
internal actual suspend fun openGeoTiffSource(location: String): RandomAccessSource = CachedSource(BrowserHttpSource.open(httpUrlOf(location)))

internal actual suspend fun openNetcdf(location: String): Map<String, ArrayDataset> =
    throw IllegalArgumentException("NetCDF files are read on the JVM only: ${location.substringAfterLast('/')}")
