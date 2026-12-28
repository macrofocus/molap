/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.io

import kotlinx.coroutines.await
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array
import kotlin.js.Promise

/**
 * A document on a web server read in the browser with `fetch` and HTTP range requests (206 Partial Content): only the
 * parts needed are downloaded. A server answering a range with the whole document (200) has it downloaded once and
 * kept.
 *
 * @author Luc Girardin
 */
class BrowserHttpSource private constructor(
    private val url: String,
    private val headers: dynamic,
    private val credentials: String?,
    override val size: Long,
) : RandomAccessSource {
    private var whole: ByteArray? = null

    /** The whole document, when the server sent all of it rather than the range asked for; null otherwise. */
    val downloaded: ByteArray? get() = whole

    /** The number of range requests made, for the tests and benchmarks. */
    var requests: Int = 0
        private set

    override suspend fun read(offset: Long, length: Int): ByteArray {
        require(offset in 0..size) { "Offset $offset out of 0..$size" }
        val end = minOf(size, offset + length)
        if (end <= offset) return ByteArray(0)
        whole?.let { return it.copyOfRange(offset.toInt(), end.toInt()) }
        requests++
        val response: dynamic = fetchRange(url, headers, credentials, offset.toDouble(), (end - 1).toDouble()).await()
        val bytes = Int8Array(response.buffer as ArrayBuffer).unsafeCast<ByteArray>()
        return if (response.status == 206) bytes else bytes.also { whole = it }.copyOfRange(offset.toInt(), end.toInt())
    }

    companion object {
        /**
         * Opens [url], whose size is asked with a HEAD request (or, without Content-Length, a range of one byte). The
         * requests carry [headers] too (e.g. those a server of the page expects, a token), and the `credentials` of
         * fetch when given ("include": the cookies of the browser for a server of another origin, "same-origin",
         * "omit"); the default of the browser otherwise.
         */
        suspend fun open(url: String, headers: Map<String, String> = emptyMap(), credentials: String? = null): BrowserHttpSource {
            val object_: dynamic = js("({})")
            for ((k, v) in headers) object_[k] = v
            val probe: dynamic = fetchSize(url, object_, credentials).await()
            val source = BrowserHttpSource(url, object_, credentials, (probe.size as Double).toLong())
            // A server answering neither HEAD nor ranges gave the whole document: kept, not downloaded again
            if ((probe.bytes.byteLength as Int) > 0) source.whole = Int8Array(probe.bytes as ArrayBuffer).unsafeCast<ByteArray>()
            return source
        }
    }
}

/** The options of fetch: [method], [headers] with the Range [range] when given, and [credentials] when given. */
private fun requestInit(method: String, headers: dynamic, credentials: String?, range: String?): dynamic {
    val init: dynamic = js("({})")
    init.method = method
    init.headers = js("Object").assign(js("({})"), headers)
    if (range != null) init.headers.Range = range
    if (credentials != null) init.credentials = credentials
    return init
}

private fun fetchRange(url: String, headers: dynamic, credentials: String?, from: Double, to: Double): Promise<dynamic> =
    jsFetchRange(url, requestInit("GET", headers, credentials, "bytes=" + from.toLong() + "-" + to.toLong()))

private fun jsFetchRange(url: String, init: dynamic): Promise<dynamic> = js(
    """fetch(url, init).then(function(r) {
        if (r.status !== 206 && r.status !== 200) throw new Error('HTTP ' + r.status + ' reading ' + url);
        return r.arrayBuffer().then(function(b) { return { status: r.status, buffer: b }; });
    })""",
) as Promise<dynamic>

/**
 * The size of the document at [url], as `{ size, bytes }`: from a HEAD request (`bytes` empty), or else a range of one
 * byte (its Content-Range), or else the whole document (`bytes`, when the server answers the range with all of it).
 */
private fun fetchSize(url: String, headers: dynamic, credentials: String?): Promise<dynamic> =
    jsFetchSize(url, requestInit("HEAD", headers, credentials, null), requestInit("GET", headers, credentials, "bytes=0-0"))

private fun jsFetchSize(url: String, head: dynamic, firstByte: dynamic): Promise<dynamic> = js(
    """fetch(url, head).then(function(r) {
        var n = r.headers.get('Content-Length');
        if (r.ok && n !== null && r.headers.get('Content-Encoding') === null) return { size: Number(n), bytes: new ArrayBuffer(0) };
        return fetch(url, firstByte).then(function(p) {
            if (p.status === 200) return p.arrayBuffer().then(function(b) { return { size: b.byteLength, bytes: b }; });
            var c = p.headers.get('Content-Range');
            if (p.status !== 206 || !c) throw new Error('No size for ' + url + ' (HTTP ' + p.status + ')');
            return { size: Number(c.substring(c.lastIndexOf('/') + 1)), bytes: new ArrayBuffer(0) };
        });
    })""",
) as Promise<dynamic>
