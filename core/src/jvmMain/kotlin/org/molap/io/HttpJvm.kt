/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.io

import kotlinx.coroutines.future.await
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.time.Duration

private val client: HttpClient by lazy {
    HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(30)).build()
}

/** Through the JVM's HttpClient: 30 seconds to connect, two minutes for the answer. */
actual suspend fun httpGet(url: String, range: String?, headers: Map<String, String>): HttpResponse {
    val request = HttpRequest.newBuilder(URI(url)).GET().timeout(Duration.ofMinutes(2)).apply {
        if (range != null) header("Range", range)
        for ((k, v) in headers) header(k, v)
    }.build()
    val response = client.sendAsync(request, BodyHandlers.ofByteArray()).await()
    return HttpResponse(response.statusCode(), response.body())
}
