/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(UnsafeWasmMemoryApi::class)

package org.molap.io

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlin.js.Promise
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.wasmMemory
import kotlin.wasm.unsafe.withScopedMemoryAllocator

/**
 * A document on a web server read in the browser with `fetch` and HTTP range requests (206 Partial Content), as S3,
 * GCS and static servers answer them: only the parts needed are downloaded. A server answering a range with the whole
 * document (200) has it downloaded once and kept. The bytes are copied in bulk through the linear memory of the module.
 *
 * @author Luc Girardin
 */
class BrowserHttpSource private constructor(
    private val url: String,
    private val headers: String,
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
        val response = fetchRange(url, headers, credentials, offset.toDouble(), (end - 1).toDouble()).awaitValue()!!
        val bytes = copy(response)
        return if (statusOf(response) == 206) bytes else bytes.also { whole = it }.copyOfRange(offset.toInt(), end.toInt())
    }

    companion object {
        /**
         * Opens [url], whose size is asked with a HEAD request (or, without Content-Length, a range of one byte). The
         * requests carry [headers] too (e.g. those a server of the page expects, a token), and the `credentials` of
         * fetch when given ("include": the cookies of the browser for a server of another origin, "same-origin",
         * "omit"); the default of the browser otherwise.
         */
        suspend fun open(url: String, headers: Map<String, String> = emptyMap(), credentials: String? = null): BrowserHttpSource {
            val json = headersJson(headers)
            val probe = fetchSize(url, json, credentials).awaitValue()!!
            val source = BrowserHttpSource(url, json, credentials, sizeOf(probe).toLong())
            // A server answering neither HEAD nor ranges gave the whole document: kept, not downloaded again
            if (lengthOf(probe) > 0) source.whole = copy(probe)
            return source
        }
    }
}

/** [headers] as a JSON object, for the JavaScript functions. */
internal fun headersJson(headers: Map<String, String>): String = headers.entries.joinToString(",", "{", "}") { (k, v) -> quote(k) + ":" + quote(v) }

private fun quote(s: String): String = buildString {
    append('"')
    for (c in s) when {
        c == '"' || c == '\\' -> append('\\').append(c)
        c < ' ' -> append("\\u").append(c.code.toString(16).padStart(4, '0'))
        else -> append(c)
    }
    append('"')
}

private fun copy(response: JsAny): ByteArray {
    val n = lengthOf(response)
    if (n == 0) return ByteArray(0)
    return withScopedMemoryAllocator { allocator ->
        val pointer = allocator.allocate(n)
        copyInto(response, wasmMemory, pointer.address.toInt())
        ByteArray(n) { (pointer + it).loadByte() }
    }
}

private suspend fun <T : JsAny?> Promise<T>.awaitValue(): T = suspendCoroutine { continuation ->
    val _ = then<JsAny?>(
        { value ->
            continuation.resume(value)
            null
        },
        { error ->
            continuation.resumeWithException(IllegalStateException(error.toString()))
            null
        },
    )
}

/** The options of fetch: [method], [headers] (JSON) with the Range [range] when given, and [credentials] when given. */
private fun requestInit(method: String, headers: String, credentials: String?, range: String?): JsAny = js(
    """(() => {
        const init = { method: method, headers: JSON.parse(headers) };
        if (range !== null) init.headers.Range = range;
        if (credentials !== null) init.credentials = credentials;
        return init;
    })()""",
)

private fun fetchRange(url: String, headers: String, credentials: String?, from: Double, to: Double): Promise<JsAny?> =
    jsFetchRange(url, requestInit("GET", headers, credentials, "bytes=" + from.toLong() + "-" + to.toLong()))

private fun jsFetchRange(url: String, init: JsAny): Promise<JsAny?> = js(
    """fetch(url, init).then(r => {
        if (r.status !== 206 && r.status !== 200) throw new Error('HTTP ' + r.status + ' reading ' + url);
        return r.arrayBuffer().then(b => ({ status: r.status, bytes: new Uint8Array(b) }));
    })""",
)

/**
 * The size of the document at [url], as `{ size, bytes }`: from a HEAD request (`bytes` empty), or else a range of one
 * byte (its Content-Range), or else the whole document (`bytes`, when the server answers the range with all of it).
 */
private fun fetchSize(url: String, headers: String, credentials: String?): Promise<JsAny?> =
    jsFetchSize(url, requestInit("HEAD", headers, credentials, null), requestInit("GET", headers, credentials, "bytes=0-0"))

private fun jsFetchSize(url: String, head: JsAny, firstByte: JsAny): Promise<JsAny?> = js(
    """fetch(url, head).then(r => {
        const n = r.headers.get('Content-Length');
        if (r.ok && n !== null && r.headers.get('Content-Encoding') === null) return { size: Number(n), bytes: new Uint8Array(0) };
        return fetch(url, firstByte).then(p => {
            if (p.status === 200) return p.arrayBuffer().then(b => ({ size: b.byteLength, bytes: new Uint8Array(b) }));
            const c = p.headers.get('Content-Range');
            if (p.status !== 206 || !c) throw new Error('No size for ' + url + ' (HTTP ' + p.status + ')');
            return { size: Number(c.substring(c.lastIndexOf('/') + 1)), bytes: new Uint8Array(0) };
        });
    })""",
)

private fun sizeOf(probe: JsAny): Double = js("probe.size")

private fun statusOf(response: JsAny): Int = js("response.status")

private fun lengthOf(response: JsAny): Int = js("response.bytes.length")

private fun copyInto(response: JsAny, memory: JsAny, address: Int): Unit = js("new Uint8Array(memory.buffer, address, response.bytes.length).set(response.bytes)")
