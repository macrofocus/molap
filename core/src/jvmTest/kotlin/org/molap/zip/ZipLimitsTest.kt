/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zip

import org.molap.compression.InflateLimitException
import org.molap.io.ByteArraySource
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry as JavaZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

/** The sizes of a zip directory are not trusted. */
class ZipLimitsTest {
    private fun zip(name: String, content: ByteArray, stored: Boolean): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(JavaZipEntry(name).apply {
                if (stored) {
                    method = JavaZipEntry.STORED
                    size = content.size.toLong()
                    crc = CRC32().apply { update(content) }.value
                }
            })
            zip.write(content)
            zip.closeEntry()
        }
    }.toByteArray()

    /** [zip] with the compressed size and size of its (single) entry in the central directory set to [size]. */
    private fun declaring(zip: ByteArray, size: Long): ByteArray {
        val bytes = zip.copyOf()
        val central = (bytes.size - 4 downTo 0).first { bytes[it] == 'P'.code.toByte() && bytes[it + 1] == 'K'.code.toByte() && bytes[it + 2] == 1.toByte() && bytes[it + 3] == 2.toByte() }
        for (field in listOf(central + 20, central + 24)) for (i in 0 until 4) bytes[field + i] = (size ushr (8 * i)).toByte()
        return bytes
    }

    @Test
    fun aStoredEntryLargerThanTheArchiveIsRefused() = runBlocking<Unit> {
        val content = "a,b\n1,2\n".encodeToByteArray()
        val archive = zip("data.csv", content, stored = true)
        ZipReader.open(ByteArraySource(archive)).use { assertContentEquals(content, it.read("data.csv")) }
        // 4 GB (just below the marker of Zip64) and 1 GB declared in a file of a few hundred bytes
        for (size in listOf(0xFFFFFFFEL, 1L shl 30)) {
            ZipReader.open(ByteArraySource(declaring(archive, size))).use { zip ->
                val entry = zip["data.csv"]!!
                assertFailsWith<IllegalArgumentException> { zip.read(entry) }
                assertContains(assertFailsWith<IllegalArgumentException> { zip.source(entry) }.message!!, "goes past its end")
            }
        }
    }

    @Test
    fun aDeflatedEntryStopsAtTheLimit() = runBlocking<Unit> {
        val zeros = ByteArray(10_000_000)
        ZipReader.open(ByteArraySource(zip("bomb", zeros, stored = false))).use { zip ->
            assertFailsWith<InflateLimitException> { zip.read(zip["bomb"]!!, limit = 1_000_000) }
            assertContentEquals(zeros, zip.read(zip["bomb"]!!))
        }
    }
}
