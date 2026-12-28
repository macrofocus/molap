/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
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

/** Through `fetch`; in a browser, the server must allow the page's origin (CORS). */
actual suspend fun httpGet(url: String, range: String?, headers: Map<String, String>): HttpResponse {
    val all = if (range != null) headers + ("Range" to range) else headers
    val response = fetchBytes(url, headersJson(all)).awaitValue()!!
    return HttpResponse(statusOf(response), copy(response))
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

private fun fetchBytes(url: String, headers: String): Promise<JsAny?> = js(
    """fetch(url, { headers: JSON.parse(headers) }).then(r => r.arrayBuffer().then(b => ({ status: r.status, bytes: new Uint8Array(b) })))""",
)

private fun statusOf(response: JsAny): Int = js("response.status")

private fun lengthOf(response: JsAny): Int = js("response.bytes.length")

private fun copyInto(response: JsAny, memory: JsAny, address: Int): Unit = js("new Uint8Array(memory.buffer, address, response.bytes.length).set(response.bytes)")
