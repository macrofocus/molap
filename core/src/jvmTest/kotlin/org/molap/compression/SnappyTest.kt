/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import org.molap.TestTools

class SnappyTest {
    private val inputs: List<Pair<String, ByteArray>> by lazy {
        val random = Random(20)
        val list = mutableListOf(
            "empty" to ByteArray(0),
            "1 byte" to byteArrayOf(7),
            "zeros" to ByteArray(1 shl 20),
            "repetitive" to "abcabcabd".repeat(30000).encodeToByteArray(),
            "random" to TestData.random(300_000, 21),
            "text" to TestData.text,
            "few doubles" to TestData.fewDoubles,
            "rounded doubles" to TestData.roundedDoubles,
            "random doubles" to TestData.randomDoubles.copyOf(1_000_000),
            "ints" to TestData.ints,
            "mixed" to TestData.mixed,
        )
        // Around the input margin, the fragment size and the literal length encodings
        for (size in listOf(2, 3, 4, 5, 14, 15, 16, 17, 59, 60, 61, 255, 256, 257, 65535, 65536, 65537, 131072, 131073, 200_000)) {
            list += "text $size" to TestData.text.copyOfRange(1000, 1000 + size)
            list += "random $size" to random.nextBytes(size)
        }
        // Long literals then long copies
        list += "literals and copies" to (TestData.random(70_000, 22).let { it + it.copyOf(5000) + it })
        list
    }

    @Test
    fun roundTrips() {
        for ((name, data) in inputs) {
            val compressed = Snappy.compress(data)
            assertTrue(compressed.size <= 32 + data.size + data.size / 6, "$name: ${compressed.size}")
            assertContentEquals(data, Snappy.decompress(compressed), name)
        }
        // With an offset, in a larger array
        val data = TestData.text.copyOf(300_000)
        val compressed = Snappy.compress(data, 1234, 200_000)
        assertContentEquals(data.copyOfRange(1234, 201_234), Snappy.decompress(byteArrayOf(1, 2, 3) + compressed + byteArrayOf(4), 3, compressed.size))
    }

    /** The reference implementation, through pyarrow: decompresses our output, and compresses vectors for us. */
    @Test
    fun referenceImplementation() {
        val python = File(TestTools.requirePyarrow())
        val dir = Files.createTempDirectory("snappy").toFile()
        try {
            inputs.forEachIndexed { i, (_, data) ->
                File(dir, "$i.bin").writeBytes(data)
                File(dir, "$i.ours").writeBytes(Snappy.compress(data))
            }
            val script = File(dir, "check.py")
            script.writeText(
                """
                import sys, os, pyarrow
                d = sys.argv[1]
                n = int(sys.argv[2])
                for i in range(n):
                    data = open(os.path.join(d, f"{i}.bin"), "rb").read()
                    ours = open(os.path.join(d, f"{i}.ours"), "rb").read()
                    back = pyarrow.decompress(ours, len(data), codec="snappy", asbytes=True)
                    if back != data:
                        print(f"MISMATCH {i}")
                    ref = pyarrow.compress(data, codec="snappy", asbytes=True)
                    open(os.path.join(d, f"{i}.ref"), "wb").write(ref)
                    print(f"OK {i} {len(ours)} {len(ref)}")
                """.trimIndent(),
            )
            val process = ProcessBuilder(python.path, "-I", script.path, dir.path, inputs.size.toString()).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(0, process.waitFor(), output)
            assertTrue("MISMATCH" !in output, output)
            val lines = output.lines().filter { it.startsWith("OK ") }
            assertEquals(inputs.size, lines.size, output)
            var identical = 0
            println()
            println(String.format("%-22s %10s %10s %10s", "input", "size", "reference", "ours"))
            inputs.forEachIndexed { i, (name, data) ->
                val ref = File(dir, "$i.ref").readBytes()
                assertContentEquals(data, Snappy.decompress(ref), "Reference vector $name")
                val ours = File(dir, "$i.ours").readBytes()
                if (ours.contentEquals(ref)) identical++
                if (data.size >= 100_000) println(String.format("%-22s %10d %10d %10d", name, data.size, ref.size, ours.size))
            }
            println("Identical to the reference: $identical of ${inputs.size}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun corruptInput() {
        val data = TestData.text.copyOf(5000) + ByteArray(3000) + TestData.random(2000, 23)
        val compressed = Snappy.compress(data)
        // Every truncation
        for (n in 0 until compressed.size) {
            assertFailsWith<IllegalArgumentException>("Truncated at $n") { Snappy.decompress(compressed, 0, n) }
        }
        // Trailing data
        assertFailsWith<IllegalArgumentException> { Snappy.decompress(compressed + byteArrayOf(0)) }
        // Invalid offsets and lengths
        assertFailsWith<IllegalArgumentException> { Snappy.decompress(byteArrayOf(4, 0x01, 0x00)) } // offset 0
        assertFailsWith<IllegalArgumentException> { Snappy.decompress(byteArrayOf(8, 0x00, 65, 0x01, 0x05)) } // offset beyond the output
        assertFailsWith<IllegalArgumentException> { Snappy.decompress(byteArrayOf(2, 0x08, 65, 66, 67)) } // literal longer than the output
        assertFailsWith<IllegalArgumentException> { Snappy.decompress(byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x7f)) } // length > 32 bits
        assertFailsWith<IllegalArgumentException> { Snappy.decompress(byteArrayOf(0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x0f, 0)) } // 4 GB from 1 byte
        assertFailsWith<IllegalArgumentException> { Snappy.decompress(byteArrayOf(0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x01)) } // varint too long
        assertFailsWith<IllegalArgumentException> { Snappy.decompress(byteArrayOf(5, 0xfc.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 1)) } // literal of 4 GB
        assertFailsWith<IllegalArgumentException> { Snappy.decompress(byteArrayOf(5, 0x00, 65, 0x0f, 0x01, 0x00, 0x00, 0x80.toByte())) } // 4-byte offset of 2^31
        assertContentEquals("AAAAA".encodeToByteArray(), Snappy.decompress(byteArrayOf(5, 0x00, 65, 0x0f, 0x01, 0x00, 0x00, 0x00))) // 4-byte offset
        // Random corruptions: an IllegalArgumentException or some output, but never anything else
        val random = Random(24)
        var failures = 0
        repeat(20_000) {
            val corrupt = compressed.copyOf()
            repeat(1 + random.nextInt(4)) { corrupt[random.nextInt(corrupt.size)] = random.nextInt(256).toByte() }
            try {
                Snappy.decompress(corrupt)
            } catch (_: IllegalArgumentException) {
                failures++
            } catch (e: Throwable) {
                fail("Unexpected $e", e)
            }
        }
        repeat(20_000) {
            val garbage = random.nextBytes(random.nextInt(64))
            try {
                Snappy.decompress(garbage)
            } catch (_: IllegalArgumentException) {
            } catch (e: Throwable) {
                fail("Unexpected $e", e)
            }
        }
        println("Corruptions detected: $failures of 20000")
    }

    @Test
    fun throughput() {
        println()
        println(String.format("%-16s %10s %10s %12s %12s", "input", "size", "snappy", "compress", "decompress"))
        for ((name, data) in listOf("text" to TestData.text, "mixed" to TestData.mixed, "rounded doubles" to TestData.roundedDoubles)) {
            val compressed = Snappy.compress(data)
            val c = measure(data.size) { Snappy.compress(data).size }
            val d = measure(data.size) { Snappy.decompress(compressed).size }
            println(String.format("%-16s %10d %10d %8.0f MB/s %8.0f MB/s", name, data.size, compressed.size, c, d))
        }
    }

    private var sink = 0

    private fun measure(size: Int, block: () -> Int): Double {
        repeat(5) { sink += block() }
        var best = Long.MAX_VALUE
        repeat(10) {
            val start = System.nanoTime()
            sink += block()
            best = minOf(best, System.nanoTime() - start)
        }
        return size / 1e6 / (best / 1e9)
    }
}
