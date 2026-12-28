/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.molap.TestTools

/**
 * Decompresses what the zstd command line compresses, at several levels, and has it decompress what [Zstd.compress]
 * compresses, if it is installed (the Parquet pages of pyarrow are tested by ParquetReaderTest).
 */
class ZstdTest {
    private val zstd by lazy { TestTools.require("zstd") }

    private fun inputs(): Map<String, ByteArray> {
        val random = Random(42)
        val text = (0 until 20_000).joinToString(" ") { listOf("alpha", "beta", "gamma", "delta", "parquet", "column", "$it")[random.nextInt(7)] }.encodeToByteArray()
        val doubles = ByteArray(800_000).also { b -> for (i in 0 until 100_000) { val v = (i % 977 * 0.25).toRawBits(); for (k in 0 until 8) b[i * 8 + k] = (v ushr (8 * k)).toByte() } }
        return mapOf(
            "empty" to ByteArray(0),
            "one" to byteArrayOf(7),
            "repetitive" to ByteArray(300_000) { (it % 3).toByte() },
            "random" to Random(1).nextBytes(200_000),
            "text" to text,
            "doubles" to doubles,
        )
    }

    private fun compress(input: ByteArray, vararg options: String): ByteArray = command(input, "-c", *options)

    private fun command(input: ByteArray, vararg options: String): ByteArray {
        val process = ProcessBuilder(listOf(zstd, "-q") + options).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        // Written from another thread, as the output may fill the pipe first
        val writer = Thread { process.outputStream.use { it.write(input) } }.also { it.start() }
        val output = process.inputStream.readBytes()
        writer.join()
        check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "zstd ${options.joinToString(" ")} failed" }
        return output
    }

    /** Larger inputs: over 2^19 bytes (the window of level 1 is then smaller than the content), text and Parquet-like columns. */
    private fun largeInputs(): Map<String, ByteArray> = mapOf(
        "long text" to TestData.text.copyOf(minOf(TestData.text.size, 700_000)),
        "mixed" to TestData.mixed.copyOf(1_200_000),
        "rounded" to TestData.roundedDoubles.copyOf(400_000),
    )

    /** Sizes around the limits of the headers (content size, literals, blocks). */
    private fun edgeInputs(): Map<String, ByteArray> {
        val text = TestData.syntheticText(140_000, seed = 9)
        return listOf(2, 7, 8, 9, 31, 32, 63, 64, 255, 256, 257, 1023, 1024, 4095, 4096, 65791, 65792, 131072, 131073, 140_000)
            .associate { "text $it" to text.copyOf(it) } +
            mapOf("run then text" to ByteArray(200_000) { if (it < 131_100) 7 else text[it - 131_100] })
    }

    @Test
    fun roundTrips() {
        for ((name, input) in inputs() + edgeInputs()) {
            for (level in listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 12, 16, 19, 22)) {
                val compressed = Zstd.compress(input, level = level)
                assertContentEquals(input, Zstd.decompress(compressed), "$name at $level")
                assertContentEquals(input, Zstd.decompress(compressed, size = input.size), "$name at $level, size known")
            }
        }
        // A range of a larger array
        val text = TestData.syntheticText(50_000)
        assertContentEquals(text.copyOfRange(1000, 41_000), Zstd.decompress(Zstd.compress(text, 1000, 40_000)))
    }

    /** The zstd command line decompresses what is compressed, as it is (no checksum) and in its frame headers. */
    @Test
    fun readByTheCommandLine() {
        TestTools.require("zstd")
        for ((name, input) in inputs() + edgeInputs() + largeInputs()) {
            for (level in listOf(1, 2, 3, 6, 9, 19)) {
                val compressed = Zstd.compress(input, level = level)
                assertContentEquals(input, command(compressed, "-d", "-c"), "$name at $level")
            }
        }
    }

    /**
     * The sizes and speeds against those of the zstd command line at the same levels: within 1–3% at 1 to 4 (5% smaller
     * on columns of doubles at 3 and 4), as small or smaller at 5 to 9, 6–11% larger at 19 (zstd parses optimally from 16).
     */
    @Test
    fun comparedWithTheCommandLine() {
        TestTools.require("zstd")
        val report = StringBuilder("| input | level | zstd (KB) | molap (KB) | ratio | molap MB/s |\n|---|---|---|---|---|---|\n")
        for ((name, input) in largeInputs() + ("doubles" to inputs()["doubles"]!!) + ("text" to inputs()["text"]!!)) {
            for (level in listOf(1, 2, 3, 4, 5, 6, 9, 19)) {
                val reference = compress(input, "-$level", "--no-check").size
                Zstd.compress(input, level = level)
                val t0 = System.nanoTime()
                val size = Zstd.compress(input, level = level).size
                val seconds = (System.nanoTime() - t0) / 1e9
                report.append("| $name | $level | ${reference / 1024} | ${size / 1024} | ${"%.3f".format(size.toDouble() / reference)} | ${"%.0f".format(input.size / seconds / 1e6)} |\n")
                assertTrue(size <= reference * (if (level < 16) 1.12 else 1.2) + 16, "$name at $level: $size bytes, zstd $reference")
            }
        }
        println(report)
    }

    @Test
    fun decompressesTheCommandLine() {
        TestTools.require("zstd")
        for ((name, input) in inputs()) {
            for (options in listOf(listOf("-1"), listOf("-3"), listOf("-19"), listOf("--ultra", "-22"), listOf("--fast=5"), listOf("-9", "--no-check"))) {
                val compressed = compress(input, *options.toTypedArray())
                assertContentEquals(input, Zstd.decompress(compressed), "$name $options")
                assertContentEquals(input, Zstd.decompress(compressed, size = input.size), "$name $options, size known")
            }
        }
    }

    @Test
    fun rejectsDamagedInput() {
        TestTools.require("zstd")
        val compressed = compress(inputs()["text"]!!, "-3")
        for (length in listOf(4, 10, compressed.size / 2, compressed.size - 1)) {
            assertFailsWith<IllegalArgumentException> { Zstd.decompress(compressed.copyOf(length)) }
        }
    }
}
