/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.array

import org.molap.io.BlobSource
import org.molap.io.BrowserDataAccess
import org.molap.io.BrowserHttpSource
import org.molap.io.CachedSource
import org.molap.io.RandomAccessSource
import org.molap.io.httpUrlOf

/** A file of the user's ([BrowserPickedFiles]), read in place; else an address read by ranges (allowing the page's origin). */
internal actual suspend fun openGeoTiffSource(location: String): RandomAccessSource =
    BrowserPickedFiles.source(location) ?: CachedSource(httpUrlOf(location).let { url -> BrowserHttpSource.open(url, BrowserDataAccess.headers(url), BrowserDataAccess.credentials(url)) })

/**
 * The files of the user's that a browser page reads in place, by parts, without reading them whole: the GeoTIFF picked
 * or dropped on the page. Each is kept for the life of the page under a location of its own
 * ("picked-file:1/dem.tif"), opened and reloaded as the files on the web are.
 *
 * @author Luc Girardin
 */
object BrowserPickedFiles {
    private const val SCHEME = "picked-file:"
    private val files = HashMap<String, JsAny>()
    private var count = 0

    /** The location of the file [name] (a File of the browser). */
    fun add(name: String, file: JsAny): String {
        // A "#" would start the selection of the location
        val location = "$SCHEME${++count}/" + name.replace('#', '_')
        files[location] = file
        return location
    }

    /** The bytes of a location given by [add], else null. */
    internal fun source(location: String): RandomAccessSource? {
        if (!location.startsWith(SCHEME)) return null
        val file = files[location.substringBefore('#')] ?: throw IllegalStateException("$location is no longer available: open it again")
        return BlobSource(file)
    }
}

internal actual suspend fun openNetcdf(location: String): Map<String, ArrayDataset> =
    throw IllegalArgumentException("NetCDF files are read on the JVM only: ${location.substringAfterLast('/')}")
