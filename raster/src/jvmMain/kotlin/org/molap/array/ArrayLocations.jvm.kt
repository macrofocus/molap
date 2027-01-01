/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.array

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.molap.io.CachedSource
import org.molap.io.FileSource
import org.molap.io.HttpSource
import org.molap.io.RandomAccessSource
import org.molap.io.httpUrlOf
import org.molap.netcdf.NetcdfDataset
import java.nio.file.Path

/** A file, or an address read by ranges (its beginning kept: the directories of a COG are read in parts). */
internal actual suspend fun openGeoTiffSource(location: String): RandomAccessSource =
    if (isAddress(location)) {
        CachedSource(HttpSource.open(httpUrlOf(location)))
    } else {
        FileSource(Path.of(location))
    }

internal actual suspend fun openNetcdf(location: String): Map<String, ArrayDataset> =
    withContext(Dispatchers.IO) {
        val at = if (isAddress(location)) httpUrlOf(location) else location
        NetcdfDataset.open(at)
    }

private val ADDRESS = Regex("^(https?|s3|gs)://", RegexOption.IGNORE_CASE)

private fun isAddress(location: String) = ADDRESS.containsMatchIn(location)
