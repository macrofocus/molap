/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.io

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.io.IOException
import platform.Foundation.NSData
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.posix.memcpy
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Through NSURLSession, the HTTP client of iOS and macOS (as the JVM's HttpClient: two minutes at most). */
@OptIn(ExperimentalForeignApi::class)
actual suspend fun httpGet(url: String, range: String?, headers: Map<String, String>): HttpResponse =
    suspendCancellableCoroutine { continuation ->
        val request = NSMutableURLRequest(uRL = NSURL(string = url))
        request.setHTTPMethod("GET")
        request.setTimeoutInterval(120.0)
        for ((k, v) in headers) request.setValue(v, forHTTPHeaderField = k)
        if (range != null) request.setValue(range, forHTTPHeaderField = "Range")
        val task = NSURLSession.sharedSession.dataTaskWithRequest(request) { data, response, error ->
            if (error != null) {
                continuation.resumeWithException(IOException(error.localizedDescription))
            } else {
                val status = (response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 0
                continuation.resume(HttpResponse(status, data?.toByteArray() ?: ByteArray(0)))
            }
        }
        continuation.invokeOnCancellation { task.cancel() }
        task.resume()
    }

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val bytes = ByteArray(length.toInt())
    if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), this.bytes, length) }
    return bytes
}
