/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assume.assumeTrue
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class InflateTest {
    private fun deflate(bytes: ByteArray, level: Int, strategy: Int = Deflater.DEFAULT_STRATEGY): ByteArray {
        val deflater = Deflater(level, true).apply { setStrategy(strategy) }
        return ByteArrayOutputStream().also { out -> DeflaterOutputStream(out, deflater).use { it.write(bytes) } }.toByteArray()
    }

    @Test
    fun inflatesWhatJavaDeflates() {
        val random = Random(42)
        val samples = listOf(
            ByteArray(0),
            "a".encodeToByteArray(),
            "abcabcabcabcabcabcabcabcabc".repeat(1000).encodeToByteArray(),
            ByteArray(200_000) { random.nextInt(256).toByte() },
            ByteArray(300_000) { (random.nextInt(8) + 'a'.code).toByte() },
            ByteArray(100_000) { 0 },
        )
        for (sample in samples) {
            for (level in listOf(0, 1, 6, 9)) {
                for (strategy in listOf(Deflater.DEFAULT_STRATEGY, Deflater.HUFFMAN_ONLY, Deflater.FILTERED)) {
                    assertContentEquals(sample, Inflate.inflateRaw(deflate(sample, level, strategy)), "level $level, strategy $strategy, ${sample.size} bytes")
                }
            }
            val gzip = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(sample) } }.toByteArray()
            assertContentEquals(sample, Inflate.gunzip(gzip))
            assertContentEquals(sample + sample, Inflate.gunzip(gzip + gzip), "concatenated members")
        }
    }

    /** The entries of a zip and the content of a gzip file, as java.util.zip reads them. */
    @Test
    fun inflatesZipAndGzipFiles() {
        val texts = (1..5).map { k -> (0 until 20_000).joinToString("\n") { "${it * k},name ${it % 100},${it / 7.0}" }.encodeToByteArray() }
        val zip = File.createTempFile("inflate", ".zip").apply { deleteOnExit() }
        ZipOutputStream(zip.outputStream()).use { out ->
            texts.forEachIndexed { i, text ->
                out.setLevel(1 + 2 * i)
                out.putNextEntry(ZipEntry("folder/$i.csv"))
                out.write(text)
                out.closeEntry()
            }
        }
        val gzip = File.createTempFile("inflate", ".gz").apply { deleteOnExit() }
        GZIPOutputStream(gzip.outputStream()).use { it.write(texts[0]) }
        assertEquals(texts.sumOf { it.size.toLong() } + texts[0].size, checkSameAsJava(listOf(zip, gzip)))
    }

    /** The documents (zip and gzip files) of the folder of the system property `molap.test.documents`; skipped without. */
    @Test
    fun inflatesTheDocumentsGiven() {
        val folder = System.getProperty("molap.test.documents")
        assumeTrue("No molap.test.documents", folder != null)
        check(File(folder).isDirectory) { "Not a folder: $folder" }
        val extensions = setOf("mtm", "mhd", "mcp", "mvf", "mtb", "msv", "mfo")
        val files = File(folder).walkTopDown().filter { it.isFile && it.extension.lowercase() in extensions && it.length() < 50_000_000 }.toList()
        assertTrue(checkSameAsJava(files) > 0, "No document in $folder")
    }

    /** Checks the content of the zip and gzip files among [files]; returns the number of bytes inflated. */
    private fun checkSameAsJava(files: List<File>): Long {
        var bytes = 0L
        var common = 0L
        var jvm = 0L
        for (file in files) {
            val content = file.readBytes()
            when {
                Inflate.isGzip(content) -> {
                    var start = System.nanoTime()
                    val expected = GZIPInputStream(content.inputStream()).use { it.readBytes() }
                    jvm += System.nanoTime() - start
                    start = System.nanoTime()
                    val actual = Inflate.gunzip(content)
                    common += System.nanoTime() - start
                    assertContentEquals(expected, actual, file.path)
                    bytes += expected.size
                }
                content.size > 2 && content[0] == 'P'.code.toByte() && content[1] == 'K'.code.toByte() -> ZipFile(file).use { zip ->
                    val rawData = rawData(content)
                    for (entry in zip.entries()) {
                        if (entry.method != ZipEntry.DEFLATED) continue
                        var start = System.nanoTime()
                        val expected = zip.getInputStream(entry).use { it.readBytes() }
                        jvm += System.nanoTime() - start
                        // The raw data of the entry, after its local header
                        val raw = rawData.getValue(entry.name)
                        start = System.nanoTime()
                        val actual = Inflate.inflateRaw(raw, size = expected.size)
                        common += System.nanoTime() - start
                        assertContentEquals(expected, actual, "${file.path} ${entry.name}")
                        bytes += expected.size
                    }
                }
            }
        }
        println("Inflated ${bytes / 1_000_000} MB of ${files.size} documents: common ${common / 1_000_000} ms, java.util.zip ${jvm / 1_000_000} ms")
        return bytes
    }

    /** The compressed data of the entries of a zip, by their names, from its directory. */
    private fun rawData(zip: ByteArray): Map<String, ByteArray> {
        fun short(at: Int) = (zip[at].toInt() and 0xff) or ((zip[at + 1].toInt() and 0xff) shl 8)
        fun int(at: Int) = short(at) or (short(at + 2) shl 16)
        val end = (zip.size - 22 downTo 0).first { int(it) == 0x06054b50 }
        var at = int(end + 16)
        return buildMap {
            repeat(short(end + 10)) {
                val nameLength = short(at + 28)
                val compressed = int(at + 20)
                val local = int(at + 42)
                val data = local + 30 + short(local + 26) + short(local + 28)
                put(zip.decodeToString(at + 46, at + 46 + nameLength), zip.copyOfRange(data, data + compressed))
                at += 46 + nameLength + short(at + 30) + short(at + 32)
            }
        }
    }

    /** A zip bomb stops at the limit with an exception of its own, not with an OutOfMemoryError. */
    @Test
    fun aBombStopsAtTheLimit() {
        val zeros = ByteArray(10_000_000)
        val bomb = deflate(zeros, 9)
        assertTrue(bomb.size < 20_000, "${bomb.size} bytes")
        val failure = assertFailsWith<InflateLimitException> { Inflate.inflateRaw(bomb, limit = 1_000_000) }
        assertEquals(1_000_000L, failure.limit)
        // Also when its header says it is small, and as gzip, of one member or several
        assertFailsWith<InflateLimitException> { Inflate.inflateRaw(bomb, size = 1_000, limit = 1_000_000) }
        val gzip = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(zeros) } }.toByteArray()
        assertFailsWith<InflateLimitException> { Inflate.gunzip(gzip, limit = 1_000_000) }
        assertFailsWith<InflateLimitException> { Inflate.gunzip(gzip + gzip, limit = 15_000_000) }
        // Up to the limit, it inflates
        assertContentEquals(zeros, Inflate.inflateRaw(bomb, limit = zeros.size))
        assertContentEquals(zeros + zeros, Inflate.gunzip(gzip + gzip, limit = 2 * zeros.size))
    }

    /** A size declared by a header allocates no more than the compressed data can inflate to. */
    @Test
    fun aDeclaredSizeIsNotAllocatedBlindly() {
        val small = deflate("abc".repeat(10).encodeToByteArray(), 6)
        // 2 GB declared for a few bytes: without the bound, an OutOfMemoryError (or an array of 2 GB)
        assertContentEquals("abc".repeat(10).encodeToByteArray(), Inflate.inflateRaw(small, size = Int.MAX_VALUE - 8))
        assertFailsWith<IllegalArgumentException> { Inflate.inflateRaw(small, 0, small.size + 10) }
    }
}
