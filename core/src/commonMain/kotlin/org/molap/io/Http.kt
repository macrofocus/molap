/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.io

/**
 * The answer to an HTTP request: its status and body.
 *
 * @author Luc Girardin
 */
class HttpResponse(val status: Int, val body: ByteArray)

/**
 * A GET of [url] with the platform's HTTP client (the JVM's HttpClient, `fetch` in a browser, NSURLSession on Apple's
 * systems), with a Range header if [range] ("bytes=0-99", "bytes=-16") and the [headers] given. Any status is
 * answered (a 404 too); only a failure to reach the server throws. The readers of objects on web servers (the keys
 * of a Zarr store) go through it; a single document read by ranges has its source instead (`HttpSource` on the JVM,
 * `BrowserHttpSource` in a browser).
 */
expect suspend fun httpGet(url: String, range: String? = null, headers: Map<String, String> = emptyMap()): HttpResponse

/** The HTTPS address of an s3:// or gs:// one (public buckets of S3 and Google Cloud Storage), any other as it is. */
fun httpUrlOf(url: String): String = when {
    url.startsWith("s3://") -> {
        val bucket = url.removePrefix("s3://").substringBefore('/')
        val path = url.removePrefix("s3://").substringAfter('/', "")
        "https://$bucket.s3.amazonaws.com/$path"
    }
    url.startsWith("gs://") -> "https://storage.googleapis.com/" + url.removePrefix("gs://")
    else -> url
}
