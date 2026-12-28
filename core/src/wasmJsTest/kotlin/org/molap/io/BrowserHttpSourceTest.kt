/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(UnsafeWasmMemoryApi::class)

package org.molap.io

import org.molap.parquet.Codec
import org.molap.parquet.ParquetDataFrame
import org.molap.parquet.ParquetOptions
import org.molap.parquet.writeParquet
import kotlinx.coroutines.test.runTest
import org.molap.dataframe.AbstractDataFrame
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlin.js.Promise
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.wasmMemory
import kotlin.wasm.unsafe.withScopedMemoryAllocator

private class Table(private val rows: Int, private val columns: Int) : AbstractDataFrame<Int, String, Any?>() {
    override val rowIndex: UniqueIndex<Int> = IntegerRangeUniqueIndex(0, rows - 1)
    override val columnIndex: UniqueIndex<String> = DefaultUniqueIndex(*Array(columns) { "c$it" })
    override fun getRowClass(row: Int): KClass<*> = Any::class
    override fun getColumnClass(column: String): KClass<*> = Double::class
    override fun getValueAt(row: Int, column: String): Any? = row * (columnIndex.getAddress(column) + 1) * 0.5
}

/** Whether the test runs in Node, which the HTTP server needs: skipped in a browser. */
private fun inNode(): Boolean = js("typeof globalThis.process?.getBuiltinModule === 'function'")

/** A Node HTTP server of [length] bytes at [address], answering HEAD and range requests, and counting them. */
private fun startServer(memory: JsAny, address: Int, length: Int): Promise<JsAny?> = js(
    """new Promise(resolve => {
        const http = globalThis.process.getBuiltinModule('http');
        const data = new Uint8Array(memory.buffer, address, length).slice();
        const state = { requests: 0, transferred: 0 };
        const server = http.createServer((req, res) => {
            if (req.method === 'HEAD') { res.writeHead(200, { 'Content-Length': data.length }); res.end(); return; }
            const m = /bytes=(\d+)-(\d+)/.exec(req.headers.range || '');
            if (m) {
                const from = +m[1], to = +m[2];
                state.requests++; state.transferred += to - from + 1;
                res.writeHead(206, { 'Content-Range': 'bytes ' + from + '-' + to + '/' + data.length, 'Content-Length': to - from + 1 });
                res.end(data.subarray(from, to + 1));
            } else {
                res.writeHead(200, { 'Content-Length': data.length }); res.end(data);
            }
        });
        server.listen(0, '127.0.0.1', () => { state.port = server.address().port; state.server = server; resolve(state); });
    })""",
)

private fun port(state: JsAny): Int = js("state.port")

private fun transferred(state: JsAny): Int = js("state.transferred")

private fun stop(state: JsAny): Unit = js("state.server.close()")

private suspend fun <T : JsAny?> Promise<T>.awaitValue(): T = suspendCoroutine { continuation ->
    val _ = then<JsAny?>({ continuation.resume(it); null }, { continuation.resumeWithException(IllegalStateException(it.toString())); null })
}

class BrowserHttpSourceTest {
    /** A Parquet file on a web server opened with a few range requests, and a column read with one more. */
    @Test
    fun openedWithRangeRequests() = runTest {
        if (!inNode()) return@runTest
        val bytes = ByteArraySink().also { Table(100_000, 8).writeParquet(it, ParquetOptions(codec = Codec.UNCOMPRESSED), emptyMap()) }.toByteArray()
        val server = withScopedMemoryAllocator { allocator ->
            val pointer = allocator.allocate(bytes.size)
            for (i in bytes.indices) (pointer + i).storeByte(bytes[i])
            startServer(wasmMemory, pointer.address.toInt(), bytes.size)
        }.awaitValue()!!
        try {
            val source = BrowserHttpSource.open("http://127.0.0.1:${port(server)}/table.parquet")
            assertEquals(bytes.size.toLong(), source.size)
            val frame = ParquetDataFrame.open(source)
            val opening = source.requests
            assertTrue(opening <= 3, "$opening requests to open")
            assertEquals(100_000, frame.rowCount)
            // Not read yet: null, from an asynchronous source
            assertEquals(null, frame.getValueAt(10, "c3"))
            frame.load(listOf("c3"))
            assertEquals(opening + 1, source.requests)
            assertEquals(75_000.0 * 4 * 0.5, frame.getValueAt(75_000, "c3"))
            println("Browser HTTP: ${bytes.size} bytes, opened with $opening requests, a column of 8 with 1 more, ${transferred(server)} bytes transferred")
            assertTrue(transferred(server) < bytes.size / 4)
        } finally {
            stop(server)
        }
    }
}
