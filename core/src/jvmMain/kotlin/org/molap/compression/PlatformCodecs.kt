/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater

/** java.util.zip, native zlib. */
internal actual object PlatformCodecs {
    actual fun gzip(bytes: ByteArray, offset: Int, length: Int, level: Int): ByteArray? {
        val deflater = Deflater(level, true)
        try {
            deflater.setInput(bytes, offset, length)
            deflater.finish()
            val out = ByteArrayOutputStream(maxOf(64, length / 3))
            // The gzip header: no name, no time, unknown OS
            out.write(byteArrayOf(0x1f, 0x8b.toByte(), 8, 0, 0, 0, 0, 0, 0, 0xff.toByte()))
            val buffer = ByteArray(64 shl 10)
            while (!deflater.finished()) {
                val n = deflater.deflate(buffer)
                out.write(buffer, 0, n)
            }
            val crc = Crc32.of(bytes, offset, length)
            val trailer = ByteArray(8)
            org.molap.io.LittleEndian.putInt(trailer, 0, crc)
            org.molap.io.LittleEndian.putInt(trailer, 4, length)
            out.write(trailer)
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    actual fun gunzip(bytes: ByteArray, offset: Int, length: Int, size: Int): ByteArray? {
        // A single member with a plain header, as Parquet pages are: inflate directly into an array of the known size
        if (size > 0 && length > 18 && bytes[offset] == 0x1f.toByte() && bytes[offset + 1] == 0x8b.toByte() && bytes[offset + 2] == 8.toByte() && bytes[offset + 3] == 0.toByte()) {
            val inflater = Inflater(true)
            try {
                inflater.setInput(bytes, offset + 10, length - 10)
                val out = ByteArray(size)
                var n = 0
                while (n < size && !inflater.finished()) {
                    val read = inflater.inflate(out, n, size - n)
                    if (read == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                    n += read
                }
                if (n == size) return out
            } finally {
                inflater.end()
            }
        }
        return GZIPInputStream(bytes.inputStream(offset, length)).use { it.readBytes() }
    }
}
