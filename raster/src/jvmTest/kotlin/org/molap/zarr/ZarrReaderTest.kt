/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zarr

import org.molap.array.ArraySlice
import org.molap.io.FileSource
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Reads the stores written by zarr-python, numcodecs and xarray (src/jvmTest/resources/zarr, by its generate.py): every
 * element of every array of codecs_v2.zarr and codecs_v3.zarr against the value it was written with.
 */
class ZarrReaderTest {
    private fun resource(name: String) = File(javaClass.getResource("/zarr/$name")!!.toURI())

    /** The value generate.py wrote at flat index [i]. */
    private fun expected(array: ZarrArray, i: Int): Double = when (array.dataType.kind) {
        ZarrDataType.Kind.FLOAT -> i * 0.25
        ZarrDataType.Kind.BOOL -> if (i % 3 == 0) 1.0 else 0.0
        ZarrDataType.Kind.INT -> (i % 120 - 60).toDouble()
        else -> (i % 120).toDouble()
    }

    /** The value at (row, column) of a 20 x 30 array of which only the block [rows) x [columns) was written. */
    private fun partly(array: ZarrArray, row: Int, column: Int, rows: Int, columns: Int): Double =
        if (row < rows && column < columns) expected(array, row * 30 + column) else -1.5

    private fun check(group: ZarrGroup, name: String) {
        val array = group.find(name) as? ZarrArray ?: fail("No array $name in $group")
        val values = runBlocking { array.readDoubles() }
        assertEquals(array.size.toInt(), values.size, name)
        for (i in values.indices) {
            val want = when (name) {
                "missing" -> partly(array, i / 30, i % 30, 16, 17)
                "sharded_missing" -> partly(array, i / 30, i % 30, 8, 9)
                else -> expected(array, i)
            }
            if (want != values[i]) fail("$name: element $i is ${values[i]}, $want expected")
        }
        // A selection with steps, starting inside a chunk and crossing chunks
        if (array.rank == 2 && name != "missing" && name != "sharded_missing") {
            val rows = ArraySlice(3, 20, 4)
            val columns = ArraySlice(5, 30, 3)
            val selected = runBlocking { array.readDoubles(listOf(rows, columns)) }
            assertEquals(rows.count * columns.count, selected.size)
            for (r in 0 until rows.count) for (c in 0 until columns.count) {
                assertEquals(expected(array, rows[r] * 30 + columns[c]), selected[r * columns.count + c], "$name[${rows[r]}, ${columns[c]}]")
            }
        }
    }

    private fun checkAll(store: ZarrStore): List<String> {
        val root = runBlocking { Zarr.open(store) } as ZarrGroup
        val names = root.arrays.map { it.name } + root.groups.flatMap { g -> g.arrays.map { "${g.name}/${it.name}" } }
        assertTrue(names.size > 10, "Arrays of ${store.description}: $names")
        val failures = mutableListOf<String>()
        for (name in names) {
            try {
                check(root, name)
            } catch (e: Throwable) {
                failures += "$name: ${e.message}"
            }
        }
        if (failures.isNotEmpty()) fail("${failures.size} of ${names.size} arrays of ${store.description} wrong:\n" + failures.joinToString("\n"))
        return names
    }

    @Test
    fun zarr2() {
        val names = checkAll(FileZarrStore(resource("codecs_v2.zarr").toPath()))
        assertTrue("blosc_blosclz_bitshuffle_blocks" in names && "fixedscaleoffset" in names, names.toString())
    }

    @Test
    fun zarr3() {
        val names = checkAll(FileZarrStore(resource("codecs_v3.zarr").toPath()))
        assertTrue("sharded_start" in names && "sharded_compressed" in names && "nested/inner" in names, names.toString())
    }

    @Test
    fun withoutConsolidatedMetadata() {
        // The hierarchy found by listing the folder: the same store without its consolidated metadata
        val folder = resource("codecs_v3.zarr").toPath()
        val store = object : ZarrStore by FileZarrStore(folder) {
            override suspend fun get(key: String): ByteArray? {
                val bytes = FileZarrStore(folder).get(key)
                // The root zarr.json without its consolidated_metadata
                return if (key == "zarr.json") """{"zarr_format": 3, "node_type": "group", "attributes": {}}""".encodeToByteArray() else bytes
            }
        }
        val root = runBlocking { Zarr.open(store) } as ZarrGroup
        assertTrue(root.arrays.size > 10, root.toString())
        check(root, "sharded_end")
        check(root, "nested/inner")
    }

    @Test
    fun shardsReadByRanges() {
        val store = FileZarrStore(resource("codecs_v3.zarr").toPath())
        val array = runBlocking { Zarr.open(store, "sharded_end") } as ZarrArray
        // One inner chunk (8 x 9) of one shard
        val values = runBlocking { array.readDoubles(listOf(ArraySlice(0, 8), ArraySlice(0, 9))) }
        assertEquals(72, values.size)
        assertEquals(1, array.chunksRead)
        assertEquals(31 * 0.25, values[1 * 9 + 1])
    }

    /**
     * A web server that does not answer ranges (as python -m http.server): the whole value sent for each range asked
     * (the inner chunks and the indices of the shards), of which the store takes the part asked for.
     */
    @Test
    fun webServerWithoutRanges() {
        val folder = resource("codecs_v3.zarr").toPath()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var ranges = 0
        server.createContext("/") { exchange ->
            if (exchange.requestHeaders.getFirst("Range") != null) ranges++
            val file = folder.resolve(exchange.requestURI.path.removePrefix("/store/"))
            if (Files.isRegularFile(file)) {
                val bytes = Files.readAllBytes(file)
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            } else {
                exchange.sendResponseHeaders(404, -1)
                exchange.close()
            }
        }
        server.start()
        try {
            val store = HttpZarrStore("http://127.0.0.1:${server.address.port}/store/")
            val names = checkAll(store)
            assertTrue("sharded_end" in names, names.toString())
            // One inner chunk of a shard: its index (the end of the shard), then the chunk, asked by ranges
            ranges = 0
            val array = runBlocking { Zarr.open(store, "sharded_end") } as ZarrArray
            val values = runBlocking { array.readDoubles(listOf(ArraySlice(0, 8), ArraySlice(0, 9))) }
            assertEquals(31 * 0.25, values[1 * 9 + 1])
            assertEquals(2, ranges, "The index and the inner chunk")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun zip() {
        val store = runBlocking { ZipZarrStore.open(FileSource(resource("climate_v3.zip").toPath())) }
        val root = runBlocking { Zarr.open(store) } as ZarrGroup
        assertEquals(setOf("t2m", "tp", "time", "lat", "lon"), root.arrays.map { it.name }.toSet())
    }
}
