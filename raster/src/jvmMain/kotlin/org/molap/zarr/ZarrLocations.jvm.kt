/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zarr

import java.io.File

internal actual fun isZarrFolder(path: String): Boolean {
    val file = File(path)
    return file.isDirectory && ZARR_METADATA.any { File(file, it).isFile }
}

/** A folder, a zip (of a file), or a web server (http(s), s3://, gs://). */
internal actual suspend fun openZarrStore(location: String): ZarrStore = ZarrStore.open(location)
