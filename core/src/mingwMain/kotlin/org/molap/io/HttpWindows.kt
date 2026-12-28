/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.io

/**
 * No HTTP client on Windows: the C library built for it (libmolap of the R package) reads files and bytes only. A reader of
 * objects on web servers (Zarr) fails with this exception there.
 */
actual suspend fun httpGet(url: String, range: String?, headers: Map<String, String>): HttpResponse =
    throw UnsupportedOperationException("HTTP is not supported by MOLAP on Windows: $url")
