/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zip

import org.molap.io.ByteArraySink
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** The deflated entries of [ZipWriter], read by java.util.zip. */
class ZipWriterDeflateTest {
    @Test
    fun readByJavaZip() {
        val text = "<row><c>value</c></row>".repeat(5000).encodeToByteArray()
        val noise = Random(1).nextBytes(4000)
        val sink = ByteArraySink()
        ZipWriter(sink).use { zip ->
            zip.add("stored.xml", text)
            zip.addDeflated("deflated.xml", text, 6)
            // Not smaller compressed: stored
            zip.addDeflated("noise.bin", noise, 9)
            zip.addDeflated("empty.xml", ByteArray(0), 6)
        }
        val file = File.createTempFile("deflate", ".zip").apply { deleteOnExit() }
        file.writeBytes(sink.toByteArray())
        ZipFile(file).use { zip ->
            val methods = zip.entries().asSequence().associate { it.name to it.method }
            assertEquals(mapOf("stored.xml" to ZipEntry.STORED, "deflated.xml" to ZipEntry.DEFLATED, "noise.bin" to ZipEntry.STORED, "empty.xml" to ZipEntry.STORED), methods)
            assertContentEquals(text, zip.getInputStream(zip.getEntry("stored.xml")).readBytes())
            assertContentEquals(text, zip.getInputStream(zip.getEntry("deflated.xml")).readBytes())
            assertContentEquals(noise, zip.getInputStream(zip.getEntry("noise.bin")).readBytes())
            assertEquals(0, zip.getInputStream(zip.getEntry("empty.xml")).readBytes().size)
            assert(zip.getEntry("deflated.xml").compressedSize < text.size / 10)
        }
        // Streamed too (the sizes in the local headers)
        java.util.zip.ZipInputStream(file.inputStream()).use { zip ->
            val names = ArrayList<String>()
            while (true) {
                val entry = zip.nextEntry ?: break
                names += entry.name
                val bytes = zip.readBytes()
                if (entry.name.endsWith(".xml") && entry.name != "empty.xml") assertContentEquals(text, bytes)
            }
            assertEquals(listOf("stored.xml", "deflated.xml", "noise.bin", "empty.xml"), names)
        }
    }
}
