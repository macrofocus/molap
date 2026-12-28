/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(UnsafeWasmMemoryApi::class)

package org.molap.zarr

import org.molap.array.ArraySlice
import org.molap.io.BlobSource
import org.molap.io.ByteArraySink
import org.molap.zip.ZipWriter
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.wasmMemory
import kotlin.wasm.unsafe.withScopedMemoryAllocator

/**
 * The stores of the files of the user in a browser: a folder of files ([BlobZarrStore]) and a zip read in parts
 * ([BlobSource] under a [ZipZarrStore]), each of a Zarr 2 array of 4 × 3 doubles in chunks of 2 × 2 (value = 10 row +
 * column), as Blobs (those of Node in the tests).
 */
class BlobZarrStoreTest {
    private fun doubles(vararg values: Double): ByteArray = ByteArray(values.size * 8).also { bytes ->
        for ((i, v) in values.withIndex()) {
            val bits = v.toRawBits()
            for (b in 0 until 8) bytes[8 * i + b] = (bits ushr (8 * b)).toByte()
        }
    }

    /** The keys and values of the store: a group with the array "x" of dimensions "a" and "b". */
    private val values: Map<String, ByteArray> = buildMap {
        put(".zgroup", """{"zarr_format": 2}""".encodeToByteArray())
        put("x/.zarray", """{"zarr_format": 2, "shape": [4, 3], "chunks": [2, 2], "dtype": "<f8", "compressor": null, "fill_value": "NaN", "order": "C", "filters": null}""".encodeToByteArray())
        put("x/.zattrs", """{"_ARRAY_DIMENSIONS": ["a", "b"]}""".encodeToByteArray())
        // Each chunk whole, padded beyond the last column
        for (ci in 0..1) for (cj in 0..1) {
            val cells = (0 until 2).flatMap { r -> (0 until 2).map { c -> 10.0 * (2 * ci + r) + (2 * cj + c) } }
            put("x/$ci.$cj", doubles(*cells.toDoubleArray()))
        }
    }

    private val expected = DoubleArray(12) { 10.0 * (it / 3) + it % 3 }

    private fun blobOf(bytes: ByteArray): JsAny = withScopedMemoryAllocator { allocator ->
        val pointer = allocator.allocate(maxOf(1, bytes.size))
        for (i in bytes.indices) (pointer + i).storeByte(bytes[i])
        makeBlob(wasmMemory, pointer.address.toInt(), bytes.size)
    }

    @Test
    fun folder() = runTest {
        val store = BlobZarrStore(values.mapValues { blobOf(it.value) }, "test.zarr")
        assertEquals(listOf(".zgroup", "x"), store.list("").sorted())
        assertContentEquals(values.getValue("x/0.1").copyOfRange(8, 24), store.getRange("x/0.1", 8, 16))
        assertContentEquals(values.getValue("x/1.1").copyOfRange(24, 32), store.getSuffix("x/1.1", 8))
        val root = Zarr.open(store) as ZarrGroup
        val x = root.find("x") as ZarrArray
        assertContentEquals(expected, x.readDoubles())
        assertEquals(listOf("a", "b"), ZarrDataset.of(root).dataVariables.single().dimensions)
    }

    @Test
    fun zip() = runTest {
        val sink = ByteArraySink()
        ZipWriter(sink).use { zip -> for ((key, value) in values) zip.add("test.zarr/$key", value) }
        val source = BlobSource(blobOf(sink.toByteArray()))
        val store = ZipZarrStore.open(source, "test.zarr.zip")
        val x = (Zarr.open(store) as ZarrGroup).find("x") as ZarrArray
        assertContentEquals(expected, x.readDoubles())
        assertContentEquals(expected.copyOfRange(3, 9), x.readDoubles(listOf(ArraySlice(1, 3), ArraySlice(0, 3))))
    }
}

private fun makeBlob(memory: JsAny, address: Int, length: Int): JsAny = js("new Blob([new Uint8Array(memory.buffer, address, length).slice()])")
