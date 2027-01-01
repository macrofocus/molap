/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zarr

import org.molap.io.BrowserHttpSource
import org.molap.io.CachedSource
import org.molap.io.httpUrlOf

/** A browser has no folders to look at. */
internal actual fun isZarrFolder(path: String): Boolean = false

/**
 * A zip on a web server, read by ranges, or any other address as a web server of the keys of the store (s3:// and gs://
 * through their HTTPS endpoints), which must allow the origin of the page (CORS).
 */
internal actual suspend fun openZarrStore(location: String): ZarrStore {
    val url = httpUrlOf(location)
    return if (url.substringBefore('?').endsWith(".zip", ignoreCase = true)) ZipZarrStore.open(CachedSource(BrowserHttpSource.open(url)), url) else HttpZarrStore(url)
}
