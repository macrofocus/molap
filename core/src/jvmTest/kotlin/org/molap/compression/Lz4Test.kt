/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith
import org.molap.TestTools

/**
 * Decompresses what the lz4 command line and pyarrow compress, if installed: frames (linked or independent blocks,
 * with or without checksums and content size), raw blocks, and the framing of Hadoop built from raw blocks.
 */
class Lz4Test {
    private fun inputs(): Map<String, ByteArray> {
        val random = Random(42)
        val text = (0 until 30_000).joinToString(" ") { listOf("alpha", "beta", "gamma", "delta", "parquet", "column", "$it")[random.nextInt(7)] }.encodeToByteArray()
        val doubles = ByteArray(800_000).also { b -> for (i in 0 until 100_000) { val v = (i % 977 * 0.25).toRawBits(); for (k in 0 until 8) b[i * 8 + k] = (v ushr (8 * k)).toByte() } }
        return mapOf(
            "empty" to ByteArray(0),
            "one" to byteArrayOf(7),
            "short" to "abcabcabcabcabcabc".encodeToByteArray(),
            "repetitive" to ByteArray(300_000) { (it % 3).toByte() },
            "zeros" to ByteArray(5_000_000),
            "random" to Random(1).nextBytes(200_000),
            "text" to text,
            "doubles" to doubles,
        )
    }

    private fun run(command: List<String>, input: ByteArray): ByteArray {
        val process = ProcessBuilder(command).start()
        val writer = Thread { process.outputStream.use { it.write(input) } }.apply { start() }
        val output = process.inputStream.readBytes()
        writer.join()
        check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { process.errorStream.readBytes().decodeToString() }
        return output
    }

    @Test
    fun framesOfTheCommandLine() {
        val lz4 = TestTools.require("lz4")
        for ((name, input) in inputs()) {
            for (options in listOf(listOf("-1"), listOf("-9"), listOf("-12"), listOf("-1", "-BD"), listOf("-1", "-BX", "--content-size"), listOf("-1", "-B4", "--no-frame-crc"))) {
                val compressed = run(listOf(lz4, "-q", "-c") + options, input)
                assertContentEquals(input, Lz4.decompressFrame(compressed), "$name $options")
                assertContentEquals(input, Lz4.decompress(compressed), "$name $options, detected")
            }
        }
    }

    /** pyarrow's lz4 (the frame format) and lz4_raw (a block, as the LZ4_RAW codec of Parquet), and Hadoop's framing. */
    @Test
    fun pyarrow() {
        val python = TestTools.requirePyarrow()
        val directory = kotlin.io.path.createTempDirectory("lz4").toFile()
        try {
            val inputs = inputs()
            inputs.entries.forEachIndexed { i, (_, data) -> File(directory, "$i.bin").writeBytes(data) }
            val script = """
                import pyarrow as pa, sys, os
                d = sys.argv[1]
                for i in range(int(sys.argv[2])):
                    data = open(os.path.join(d, f"{i}.bin"), "rb").read()
                    open(os.path.join(d, f"{i}.frame"), "wb").write(pa.compress(data, codec="lz4", asbytes=True))
                    open(os.path.join(d, f"{i}.raw"), "wb").write(pa.compress(data, codec="lz4_raw", asbytes=True))
            """.trimIndent()
            val process = ProcessBuilder(python, "-I", "-c", script, directory.path, inputs.size.toString()).redirectErrorStream(true).start()
            val output = process.inputStream.readBytes().decodeToString()
            check(process.waitFor(120, TimeUnit.SECONDS) && process.exitValue() == 0) { output }
            inputs.entries.forEachIndexed { i, (name, data) ->
                val frame = File(directory, "$i.frame").readBytes()
                val raw = File(directory, "$i.raw").readBytes()
                assertContentEquals(data, Lz4.decompress(frame), "$name, pyarrow frame")
                assertContentEquals(data, Lz4.decompressBlock(raw, size = data.size), "$name, pyarrow raw block")
                if (data.isNotEmpty()) assertContentEquals(data, Lz4.decompress(raw, size = data.size), "$name, raw block detected")
                // Hadoop's framing: the decompressed and compressed sizes, big-endian, then the block
                val hadoop = java.nio.ByteBuffer.allocate(8 + raw.size).putInt(data.size).putInt(raw.size).put(raw).array()
                assertContentEquals(data, Lz4.decompress(hadoop, size = data.size), "$name, Hadoop framing")
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsDamagedInput() {
        val lz4 = TestTools.require("lz4")
        val input = inputs()["text"]!!
        val compressed = run(listOf(lz4, "-q", "-c", "-1"), input)
        for (length in listOf(3, 10, compressed.size / 2, compressed.size - 9)) {
            assertFailsWith<IllegalArgumentException> { Lz4.decompressFrame(compressed.copyOf(length)) }
        }
        // A match before the start of the output
        assertFailsWith<IllegalArgumentException> { Lz4.decompressBlock(byteArrayOf(0x10, 'a'.code.toByte(), 5, 0)) }
        val random = Random(7)
        repeat(2000) {
            val garbage = random.nextBytes(random.nextInt(1, 200))
            try {
                Lz4.decompressBlock(garbage)
            } catch (e: IllegalArgumentException) {
                // Expected
            }
        }
    }
}
