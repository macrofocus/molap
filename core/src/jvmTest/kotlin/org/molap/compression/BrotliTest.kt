/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.molap.TestTools

/**
 * Brotli against the brotli command line, if installed: what it compresses at each quality and window is decompressed,
 * and what is compressed at each quality it decompresses (the pages of pyarrow are tested by ParquetReaderTest).
 */
class BrotliTest {
    private val brotli = TestTools.find("brotli")

    private fun inputs(): Map<String, ByteArray> {
        val random = Random(42)
        val english = (0 until 20_000).joinToString(" ") { listOf("the", "people", "government", "information", "between", "children", "${it % 1000}")[random.nextInt(7)] }.encodeToByteArray()
        val doubles = ByteArray(800_000).also { b -> for (i in 0 until 100_000) { val v = (i % 977 * 0.25).toRawBits(); for (k in 0 until 8) b[i * 8 + k] = (v ushr (8 * k)).toByte() } }
        return mapOf(
            "empty" to ByteArray(0),
            "one" to byteArrayOf(7),
            "repetitive" to ByteArray(300_000) { (it % 3).toByte() },
            "random" to Random(1).nextBytes(200_000),
            "english" to english,
            "doubles" to doubles,
        )
    }

    private fun run(command: List<String>, input: ByteArray): ByteArray {
        val process = ProcessBuilder(command).start()
        val writer = Thread { process.outputStream.use { it.write(input) } }.apply { start() }
        val output = process.inputStream.readBytes()
        writer.join()
        check(process.waitFor(120, TimeUnit.SECONDS) && process.exitValue() == 0) { process.errorStream.readBytes().decodeToString() }
        return output
    }

    @Test
    fun dictionaryOfTheRfc() {
        val sha = MessageDigest.getInstance("SHA-256").digest(BrotliDictionary.data).joinToString("") { "%02x".format(it) }
        assertEquals("20e42eb1b511c21806d4d227d07e5dd06877d8ce7b3a817f378f313653f35c70", sha)
    }

    @Test
    fun decompressesTheCommandLine() {
        val brotli = TestTools.require("brotli")
        for ((name, input) in inputs()) {
            for (options in listOf(listOf("-q", "0"), listOf("-q", "1"), listOf("-q", "5"), listOf("-q", "9", "-w", "16"), listOf("-q", "11", "-w", "24"), listOf("-q", "4", "-w", "10"))) {
                val compressed = run(listOf(brotli, "-c") + options, input)
                assertContentEquals(input, Brotli.decompress(compressed), "$name $options")
                assertContentEquals(input, Brotli.decompress(compressed, size = input.size), "$name $options, size known")
            }
        }
    }

    /** What is compressed at each quality is decompressed by our decoder and by the command line. */
    @Test
    fun compresses() {
        for ((name, input) in inputs()) {
            for (quality in listOf(0, 1, 3, 5, 7, 9, 10, 11)) {
                if (quality >= 10 && input.size > 300_000) continue
                for (window in listOf(16, 22)) {
                    val compressed = Brotli.compress(input, quality = quality, windowBits = window)
                    assertContentEquals(input, Brotli.decompress(compressed, size = input.size), "$name q$quality w$window")
                    if (brotli != null) assertContentEquals(input, run(listOf(brotli, "-d", "-c"), compressed), "$name q$quality w$window, brotli -d")
                }
            }
        }
        // About as small as the reference at the same quality, and smaller than gzip on columns of numbers
        val doubles = inputs()["doubles"]!!
        assertTrue(Brotli.compress(doubles, quality = 5).size < Gzip.compress(doubles, level = 6).size)
        if (brotli != null) {
            for (name in listOf("english", "doubles")) {
                val input = inputs()[name]!!
                for (quality in listOf(1, 5, 9)) {
                    val ours = Brotli.compress(input, quality = quality).size
                    val reference = run(listOf(brotli, "-c", "-q", "$quality"), input).size
                    assertTrue(ours <= reference * 1.05, "$name q$quality: $ours bytes, the reference $reference")
                }
            }
        }
    }

    @Test
    fun rejectsDamagedInput() {
        val brotli = TestTools.require("brotli")
        val compressed = run(listOf(brotli, "-c", "-q", "5"), inputs()["english"]!!)
        for (length in listOf(1, 10, compressed.size / 2, compressed.size - 1)) {
            assertFailsWith<IllegalArgumentException> { Brotli.decompress(compressed.copyOf(length)) }
        }
    }
}
