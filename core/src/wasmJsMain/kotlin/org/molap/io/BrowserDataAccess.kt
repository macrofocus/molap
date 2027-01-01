/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalWasmJsInterop::class)

package org.molap.io

/**
 * What the requests for data to a server carry beyond the defaults of the browser: headers (e.g. the `Authorization`
 * of the owner of a dataset, a token given to an embedded application) and the cookies of the browser for that server
 * (`credentials: 'include'`, which a cross-origin request does not send by default). Granted for the origin of a
 * server, never for the others, and used for the arrays on web servers that `ArrayLocations` of molap-raster
 * opens; the other requests of an application add [headers] and [credentials] themselves ([BrowserHttpSource.open]).
 *
 * A server of another origin than the page has to allow them by CORS (`Access-Control-Allow-Headers`, and
 * `Access-Control-Allow-Credentials: true` with the origin of the page rather than `*`).
 *
 * @author Luc Girardin
 */
object BrowserDataAccess {
    private class Grant(val headers: Map<String, String>, val withCredentials: Boolean)

    /** By origin, e.g. "https://data.example.com". */
    private val grants = HashMap<String, Grant>()

    /**
     * Sends [headers] with the requests to the origin of [url] (relative to the page, or absolute), and the cookies of
     * the browser for it when [withCredentials]; replaces what was granted to that origin before.
     */
    fun grant(url: String, headers: Map<String, String> = emptyMap(), withCredentials: Boolean = false) {
        val origin = originOf(url) ?: return
        if (headers.isEmpty() && !withCredentials) grants.remove(origin) else grants[origin] = Grant(headers, withCredentials)
    }

    /** No longer sends anything more to the origin of [url]. */
    fun revoke(url: String) {
        originOf(url)?.let { grants.remove(it) }
    }

    /** The headers granted to the origin of [url]. */
    fun headers(url: String): Map<String, String> = grantOf(url)?.headers.orEmpty()

    /** The `credentials` of a request to [url]: "include" when granted, else null (the default of the browser). */
    fun credentials(url: String): String? = if (grantOf(url)?.withCredentials == true) "include" else null

    private fun grantOf(url: String): Grant? = if (grants.isEmpty()) null else originOf(url)?.let { grants[it] }

    /** The origin of [url] resolved against the page, null for those without one (data:, blob:, invalid). */
    private fun originOf(url: String): String? = jsOrigin(url)?.toString()?.takeIf { it != "null" }

    /** Whether [url] is on the server of the page. */
    fun isSameOrigin(url: String): Boolean = originOf(url) == jsPageOrigin()
}

private fun jsOrigin(url: String): JsString? = js(
    """(function () { try { return new URL(url, window.location.href).origin; } catch (e) { return null; } })()"""
)

private fun jsPageOrigin(): String = js("window.location.origin")
