/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zarr

/** The folders are not looked at on iOS. */
internal actual fun isZarrFolder(path: String): Boolean = false

/** A web server of the keys of the store (s3:// and gs:// through their HTTPS endpoints). */
internal actual suspend fun openZarrStore(location: String): ZarrStore {
    require("://" in location) { "Only addresses are read on iOS: $location" }
    return HttpZarrStore(location)
}
