/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.io

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A document replaced on the server while it is read fails rather than mixing its versions. */
class HttpSourceTest {
    private class Server {
        @Volatile var bytes = ByteArray(1000) { it.toByte() }
        @Volatile var etag = "\"v1\""
        @Volatile var ranges = true
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                val b = bytes
                exchange.responseHeaders.add("ETag", etag)
                val range = exchange.requestHeaders.getFirst("Range")
                when {
                    exchange.requestMethod == "HEAD" -> {
                        exchange.responseHeaders.add("Content-Length", b.size.toString())
                        exchange.sendResponseHeaders(200, -1)
                    }
                    range != null && ranges -> {
                        val (from, to) = range.removePrefix("bytes=").split('-').map { it.toInt() }
                        val last = minOf(to, b.size - 1)
                        exchange.responseHeaders.add("Content-Range", "bytes $from-$last/${b.size}")
                        exchange.sendResponseHeaders(206, (last - from + 1).toLong())
                        exchange.responseBody.write(b, from, last - from + 1)
                    }
                    else -> {
                        exchange.sendResponseHeaders(200, b.size.toLong())
                        exchange.responseBody.write(b)
                    }
                }
                exchange.close()
            }
            start()
        }
        val url get() = "http://127.0.0.1:${server.address.port}/document"
    }

    private fun withServer(block: suspend (Server) -> Unit) {
        val server = Server()
        try { runBlocking { block(server) } } finally { server.server.stop(0) }
    }

    @Test
    fun rangesOfTheSameDocumentAreRead() = withServer { server ->
        val source = HttpSource.open(server.url)
        assertContentEquals(ByteArray(10) { (it + 100).toByte() }, source.read(100, 10))
        assertContentEquals(ByteArray(10) { (it + 200).toByte() }, source.read(200, 10))
    }

    @Test
    fun aDocumentWithAnotherEtagFails() = withServer { server ->
        val source = HttpSource.open(server.url)
        source.read(0, 10)
        server.etag = "\"v2\""
        val failure = assertFailsWith<IOException> { source.read(100, 10) }
        assertTrue("changed on the server" in failure.message.orEmpty(), failure.message)
    }

    @Test
    fun aDocumentOfAnotherSizeFails() = withServer { server ->
        val source = HttpSource.open(server.url)
        source.read(0, 10)
        server.etag = "\"v1\""
        server.bytes = ByteArray(2000)
        assertFailsWith<IOException> { source.read(100, 10) }
        server.ranges = false
        assertFailsWith<IOException> { source.read(100, 10) }
    }
}
