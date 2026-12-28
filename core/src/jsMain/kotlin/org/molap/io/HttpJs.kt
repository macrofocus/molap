/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.io

import kotlinx.coroutines.await
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array
import kotlin.js.Promise

/** Through `fetch`; in a browser, the server must allow the page's origin (CORS). */
actual suspend fun httpGet(url: String, range: String?, headers: Map<String, String>): HttpResponse {
    val headersObject: dynamic = js("({})")
    for ((k, v) in headers) headersObject[k] = v
    if (range != null) headersObject["Range"] = range
    val response: dynamic = fetchBytes(url, headersObject).await()
    return HttpResponse(response.status as Int, Int8Array(response.buffer as ArrayBuffer).unsafeCast<ByteArray>())
}

private fun fetchBytes(url: String, headers: dynamic): Promise<dynamic> = js(
    """fetch(url, { headers: headers }).then(function(r) {
        return r.arrayBuffer().then(function(b) { return { status: r.status, buffer: b }; });
    })""",
) as Promise<dynamic>
