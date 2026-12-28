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
 * A Blob of the browser, such as a File the user picked or dropped on the page, read in parts (`slice`, then
 * `arrayBuffer`): only the parts needed are read from the disk, as [BrowserHttpSource] downloads only the ranges
 * needed, so that a large zip is not read whole into the memory of the page.
 *
 * @author Luc Girardin
 */
class BlobSource(val blob: JsAny) : RandomAccessSource {
    override val size: Long = blobSize(blob).toLong()

    override suspend fun read(offset: Long, length: Int): ByteArray {
        require(offset in 0..size) { "Offset $offset out of 0..$size" }
        val end = minOf(size, offset + length)
        if (end <= offset) return ByteArray(0)
        return readBlob(blob, offset, end)
    }

    /** The whole blob. */
    suspend fun readAll(): ByteArray = read(0, size.toInt())
}

/** The bytes of [blob] from [start] to [end] (excluded). */
suspend fun readBlob(blob: JsAny, start: Long, end: Long): ByteArray =
    copyBytes(blobBytes(blob, start.toDouble(), end.toDouble()).awaitBlob()!!)

/** The size of [blob] in bytes. */
fun blobSize(blob: JsAny): Double = js("blob.size")

/** A Uint8Array copied to an array of Kotlin, in bulk through the linear memory of the module. */
private fun copyBytes(array: JsAny): ByteArray {
    val n = uint8Length(array)
    if (n == 0) return ByteArray(0)
    return withScopedMemoryAllocator { allocator ->
        val pointer = allocator.allocate(n)
        uint8CopyInto(array, wasmMemory, pointer.address.toInt())
        ByteArray(n) { (pointer + it).loadByte() }
    }
}

private suspend fun <T : JsAny?> Promise<T>.awaitBlob(): T = suspendCoroutine { continuation ->
    val _ = then<JsAny?>(
        { value ->
            continuation.resume(value)
            null
        },
        { error ->
            continuation.resumeWithException(IllegalStateException("Could not read the file: $error"))
            null
        },
    )
}

private fun blobBytes(blob: JsAny, start: Double, end: Double): Promise<JsAny?> =
    js("blob.slice(start, end).arrayBuffer().then(b => new Uint8Array(b))")

private fun uint8Length(array: JsAny): Int = js("array.length")

private fun uint8CopyInto(array: JsAny, memory: JsAny, address: Int): Unit = js("new Uint8Array(memory.buffer, address, array.length).set(array)")
