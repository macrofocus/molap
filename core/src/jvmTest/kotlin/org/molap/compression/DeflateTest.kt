/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

import java.io.ByteArrayInputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import org.junit.Assume.assumeTrue
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DeflateTest {
    private fun javaInflate(raw: ByteArray, size: Int): ByteArray {
        val inflater = Inflater(true)
        inflater.setInput(raw)
        // One more byte to detect too long an output
        val out = ByteArray(size + 1)
        var n = 0
        while (!inflater.finished()) {
            val r = inflater.inflate(out, n, out.size - n)
            check(r > 0 || inflater.finished() || !inflater.needsInput()) { "Truncated deflate data" }
            check(n + r < out.size) { "Too much inflated data" }
            n += r
        }
        // The stream must end exactly at the end of the input
        assertEquals(0, inflater.remaining, "Trailing data")
        inflater.end()
        return out.copyOf(n)
    }

    private fun javaDeflate(bytes: ByteArray, level: Int): ByteArray {
        val deflater = Deflater(level, true)
        deflater.setInput(bytes)
        deflater.finish()
        val out = java.io.ByteArrayOutputStream(bytes.size / 2 + 64)
        val buffer = ByteArray(65536)
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
        deflater.end()
        return out.toByteArray()
    }

    private fun checkRoundTrips(name: String, data: ByteArray, levels: IntProgression = 0..9) {
        for (level in levels) {
            val raw = Deflate.deflateRaw(data, level = level)
            assertContentEquals(data, javaInflate(raw, data.size), "$name at level $level through java.util.zip")
            assertContentEquals(data, Inflate.inflateRaw(raw), "$name at level $level through Inflate")
            val gz = Deflate.gzip(data, level = level)
            assertContentEquals(data, GZIPInputStream(ByteArrayInputStream(gz)).readBytes(), "$name gzip at level $level")
            assertContentEquals(data, Inflate.gunzip(gz), "$name gunzip at level $level through Inflate")
        }
    }

    @Test
    fun roundTrips() {
        checkRoundTrips("empty", ByteArray(0))
        checkRoundTrips("1 byte", byteArrayOf(42))
        checkRoundTrips("2 bytes", byteArrayOf(42, 43))
        checkRoundTrips("3 bytes", byteArrayOf(1, 1, 1))
        checkRoundTrips("repetitive", "abcabcabd".repeat(20000).encodeToByteArray())
        checkRoundTrips("zeros", ByteArray(1 shl 20))
        checkRoundTrips("random", TestData.random(100_000))
        checkRoundTrips("random 1.5 MB", TestData.random(1_500_000), 0..9 step 3)
        checkRoundTrips("text", TestData.text.copyOf(200_000))
        checkRoundTrips("text 3 MB", TestData.text, 0..9 step 3)
        checkRoundTrips("synthetic text", TestData.syntheticText(500_000))
        checkRoundTrips("mixed", TestData.mixed, 0..9 step 3)
        checkRoundTrips("doubles", TestData.fewDoubles.copyOf(300_000))
        checkRoundTrips("ints", TestData.ints.copyOf(300_000))
        // Small sizes
        val random = Random(7)
        for (size in 0..300) {
            val data = ByteArray(size) { (random.nextInt(4) + 'a'.code).toByte() }
            checkRoundTrips("small $size", data, 1..9 step 2)
        }
    }

    @Test
    fun allLevelsOnLargeInputs() {
        checkRoundTrips("text 3 MB", TestData.text)
        checkRoundTrips("mixed", TestData.mixed)
        checkRoundTrips("random 1.5 MB", TestData.random(1_500_000))
    }

    @Test
    fun heterogeneousBlocks() {
        // Stored, fixed and dynamic blocks, split where the data changes
        val text = TestData.text
        val data = TestData.random(50_000, 14) + text.copyOf(50_000) + ByteArray(50_000) + TestData.random(5_000, 15) +
            text.copyOfRange(100_000, 130_000) + TestData.random(70_000, 16) + "abc".repeat(10_000).encodeToByteArray() +
            TestData.fewDoubles.copyOf(100_000) + TestData.random(100, 17)
        checkRoundTrips("heterogeneous", data)
    }

    @Test
    fun longCodes() {
        // Frequencies following the Fibonacci sequence give Huffman codes longer than 15 bits, limited by package-merge
        val counts = IntArray(27)
        counts[0] = 1
        counts[1] = 1
        for (i in 2 until counts.size) counts[i] = counts[i - 1] + counts[i - 2]
        val data = ByteArray(counts.sum())
        var n = 0
        for (i in counts.indices) repeat(counts[i]) { data[n++] = (i * 7).toByte() }
        // Shuffled, so that the matches are few and short
        val random = Random(18)
        for (i in data.size - 1 downTo 1) {
            val j = random.nextInt(i + 1)
            val t = data[i]
            data[i] = data[j]
            data[j] = t
        }
        checkRoundTrips("Fibonacci", data)
    }

    @Test
    fun offsetAndLength() {
        val data = TestData.text.copyOf(100_000)
        for (level in listOf(0, 1, 6, 9)) {
            val raw = Deflate.deflateRaw(data, 1234, 50_000, level)
            assertContentEquals(data.copyOfRange(1234, 51234), javaInflate(raw, 50_000))
            val gz = Deflate.gzip(data, 1234, 50_000, level)
            assertContentEquals(data.copyOfRange(1234, 51234), GZIPInputStream(ByteArrayInputStream(gz)).readBytes())
        }
    }

    @Test
    fun matchesAcrossBlocks() {
        // 20000 random bytes are more than a block of literals; repeated, they are matches to the previous blocks
        val random = TestData.random(20_000, 8)
        val data = random + random + TestData.random(5_000, 9) + random.copyOfRange(10_000, 20_000)
        checkRoundTrips("across blocks", data)
        for (level in 1..9) {
            val raw = Deflate.deflateRaw(data, level = level)
            assertTrue(raw.size < 25_000 + 1000, "The repeats are not matched at level $level: ${raw.size}")
        }
    }

    @Test
    fun maxLengthAndDistance() {
        // Runs of 258 bytes
        val zeros = ByteArray(1 shl 20)
        for (level in 1..9) {
            val raw = Deflate.deflateRaw(zeros, level = level)
            val zlib = javaDeflate(zeros, level).size
            assertTrue(raw.size <= zlib + 16, "Zeros at level $level: ${raw.size} vs zlib $zlib")
        }
        // The only previous occurrence of each byte is exactly 32768 bytes back
        val random = TestData.random(32768, 10)
        val data = random + random
        checkRoundTrips("distance 32768", data)
        for (level in 1..9) {
            val raw = Deflate.deflateRaw(data, level = level)
            assertTrue(raw.size < 32768 + 1000, "Distance 32768 at level $level: ${raw.size}")
        }
        // Each length from 3 to 258 at distances around 32768
        val r = Random(11)
        val out = java.io.ByteArrayOutputStream()
        out.write(TestData.random(40_000, 12))
        for (length in 3..258) {
            val all = out.toByteArray()
            val distance = 32768 - r.nextInt(3)
            out.write(all, all.size - distance, length)
            out.write(r.nextInt(256))
        }
        checkRoundTrips("lengths", out.toByteArray())
    }

    @Test
    fun crc32() {
        val data = TestData.random(100_003, 13)
        for ((offset, length) in listOf(0 to 0, 0 to 1, 3 to 7, 5 to 8, 1 to 100_000, 0 to 100_003)) {
            val crc = CRC32()
            crc.update(data, offset, length)
            assertEquals(crc.value.toInt(), Deflate.crc32(data, offset, length))
        }
        val crc = CRC32()
        crc.update(data)
        assertEquals(crc.value.toInt(), Deflate.crc32(data, 50_001, 50_002, Deflate.crc32(data, 0, 50_001)))
        assertEquals(0xCBF43926.toInt(), Deflate.crc32("123456789".encodeToByteArray()))
    }

    @Test
    fun sizesAgainstZlib() {
        val inputs = listOf(
            "text (Python docs+stdlib)" to TestData.text,
            "1M doubles, 12 distinct" to TestData.fewDoubles,
            "1M doubles, 2 decimals" to TestData.roundedDoubles,
            "1M random doubles" to TestData.randomDoubles,
            "1M ints mixed" to TestData.ints,
            "mixed pages of the above" to TestData.mixed,
            "synthetic text" to TestData.syntheticText(2_000_000),
        )
        println()
        println(String.format("%-27s %5s %10s %10s %10s %8s", "input", "level", "size", "zlib", "ours", "ours/zlib"))
        for ((name, data) in inputs) {
            for (level in listOf(1, 6, 9)) {
                val zlib = javaDeflate(data, level).size
                val ours = Deflate.deflateRaw(data, level = level).size
                println(String.format("%-27s %5d %10d %10d %10d %8.2f%%", name, level, data.size, zlib, ours, 100.0 * ours / zlib))
                assertTrue(ours <= zlib * 1.03, "$name at level $level: $ours vs $zlib")
            }
        }
    }

    /** The speeds, printed: a benchmark, which runs only with the environment variable MOLAP_BENCHMARK=deflate. */
    @Test
    fun throughput() {
        assumeTrue("MOLAP_BENCHMARK is not deflate", System.getenv("MOLAP_BENCHMARK") == "deflate")
        val inputs = listOf("text" to TestData.text, "1M doubles, 2 decimals" to TestData.roundedDoubles, "mixed" to TestData.mixed)
        println()
        println(String.format("%-24s %5s %12s %12s", "input", "level", "zlib MB/s", "ours MB/s"))
        for ((name, data) in inputs) {
            for (level in listOf(1, 6, 9)) {
                val zlib = measure(data) { javaDeflate(it, level).size }
                val ours = measure(data) { Deflate.deflateRaw(it, level = level).size }
                println(String.format("%-24s %5d %12.1f %12.1f", name, level, zlib, ours))
            }
        }
        val crc = measure(TestData.mixed, 20) { Deflate.crc32(it) }
        val javaCrc = measure(TestData.mixed, 20) { val c = CRC32(); c.update(it); c.value.toInt() }
        println(String.format("CRC-32: java.util.zip %.0f MB/s, ours %.0f MB/s", javaCrc, crc))
    }

    private var sink = 0

    /** MB/s of the best of the runs after a warm up. */
    private fun measure(data: ByteArray, runs: Int = 5, block: (ByteArray) -> Int): Double {
        repeat(3) { sink += block(data) }
        var best = Long.MAX_VALUE
        repeat(runs) {
            val start = System.nanoTime()
            sink += block(data)
            best = minOf(best, System.nanoTime() - start)
        }
        return data.size / 1e6 / (best / 1e9)
    }
}
