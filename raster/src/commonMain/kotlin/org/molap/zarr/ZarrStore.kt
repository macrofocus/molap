/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zarr

import org.molap.io.RandomAccessSource
import org.molap.io.httpGet
import org.molap.zip.ZipFormat
import org.molap.zip.ZipReader

/**
 * Where a Zarr hierarchy is stored: values (the metadata documents, the chunks) under keys such as "t2m/zarr.json" or
 * "t2m/c/0/1/2", read whole or in part (the inner chunks of a shard). A folder, a zip, a web server (S3, Google Cloud
 * Storage, any HTTP server), or memory.
 *
 * @author Luc Girardin
 */
interface ZarrStore : AutoCloseable {
    /** The value of [key], null when there is none. */
    suspend fun get(key: String): ByteArray?

    /** The [length] bytes of [key] from [offset], null when there is no such key. */
    suspend fun getRange(key: String, offset: Long, length: Int): ByteArray? =
        get(key)?.let { it.copyOfRange(offset.toInt().coerceAtMost(it.size), (offset + length).toInt().coerceAtMost(it.size)) }

    /** The last [length] bytes of [key] (the index of a shard), null when there is no such key. */
    suspend fun getSuffix(key: String, length: Int): ByteArray? = get(key)?.let { it.copyOfRange(maxOf(0, it.size - length), it.size) }

    /**
     * The names of the children of [prefix] ("" for the root, else ending with "/"), null when the store cannot list
     * them (a web server): its hierarchy is then known from consolidated metadata only.
     */
    suspend fun list(prefix: String): List<String>? = null

    /** Where it is, for messages. */
    val description: String

    override fun close() {}

    /** Holds the platform's ways to open a store (a folder or a zip on the JVM). */
    companion object
}

/**
 * The values of a map.
 *
 * @author Luc Girardin
 */
class MemoryZarrStore(private val values: Map<String, ByteArray>, override val description: String = "memory") : ZarrStore {
    override suspend fun get(key: String): ByteArray? = values[key]

    override suspend fun list(prefix: String): List<String> =
        values.keys.filter { it.startsWith(prefix) }.map { it.substring(prefix.length).substringBefore('/') }.distinct()
}

/**
 * A zip of a Zarr hierarchy (the ZipStore of zarr-python), read through [source] (a file, an array, a document on a
 * web server read by ranges). The hierarchy may be at the root of the zip or in a single folder of it.
 *
 * @author Luc Girardin
 */
class ZipZarrStore private constructor(private val zip: ZipReader, private val root: String, override val description: String) : ZarrStore {
    override suspend fun get(key: String): ByteArray? = zip[root + key]?.let { zip.read(it) }

    override suspend fun getRange(key: String, offset: Long, length: Int): ByteArray? {
        val entry = zip[root + key] ?: return null
        if (entry.method != ZipFormat.STORED) return super.getRange(key, offset, length)
        val source = zip.source(entry)
        return source.read(offset, minOf(length.toLong(), source.size - offset).toInt())
    }

    override suspend fun getSuffix(key: String, length: Int): ByteArray? {
        val entry = zip[root + key] ?: return null
        if (entry.method != ZipFormat.STORED) return super.getSuffix(key, length)
        val source = zip.source(entry)
        val n = minOf(length.toLong(), source.size)
        return source.read(source.size - n, n.toInt())
    }

    override suspend fun list(prefix: String): List<String> {
        val full = root + prefix
        return zip.entries.map { it.name }.filter { it.startsWith(full) && it.length > full.length }
            .map { it.substring(full.length).substringBefore('/') }.distinct()
    }

    override fun close() = zip.close()

    companion object {
        /** Opens the zip read from [source]; [description] names it in the messages. */
        suspend fun open(source: RandomAccessSource, description: String = "zip"): ZipZarrStore {
            val zip = ZipReader.open(source)
            val names = zip.entries.map { it.name }
            val metadata = setOf("zarr.json", ".zgroup", ".zarray", ".zmetadata")
            // The hierarchy at the root, or in the one folder holding the metadata of the root (a "data.zarr/" folder)
            val root = if (names.any { it in metadata }) "" else {
                names.filter { it.substringAfterLast('/') in metadata }.minByOrNull { it.count { c -> c == '/' } }
                    ?.substringBeforeLast('/', "")?.let { if (it.isEmpty()) "" else "$it/" } ?: ""
            }
            return ZipZarrStore(zip, root, description)
        }
    }
}

/**
 * A Zarr hierarchy on a web server, its keys under [baseUrl]: any HTTP(S) server, and the public buckets of S3
 * (s3://bucket/path) and Google Cloud Storage (gs://bucket/path) through their HTTPS endpoints. A missing key answers
 * 404, or 403 on buckets that do not let their content be listed. Without listing, the hierarchy is read from its
 * consolidated metadata. In a browser, the server must allow the page's origin (CORS).
 *
 * @author Luc Girardin
 */
class HttpZarrStore(baseUrl: String, private val headers: Map<String, String> = emptyMap()) : ZarrStore {
    /** The HTTPS address of the hierarchy, without a slash at the end. */
    val baseUrl: String = httpUrlOf(baseUrl).trimEnd('/')

    override val description: String get() = baseUrl

    /** The number of requests made, for the tests and benchmarks. */
    var requests: Int = 0
        private set

    private fun url(key: String) = "$baseUrl/" + key.split('/').joinToString("/") { encodePathSegment(it) }

    private suspend fun request(key: String, range: String?): ByteArray? {
        requests++
        val response = httpGet(url(key), range, headers)
        return when (response.status) {
            206 -> response.body
            // A server that does not answer ranges (python -m http.server) sends the whole value: its part asked for
            200 -> if (range == null) response.body else partOf(response.body, range)
            403, 404 -> null
            else -> throw IllegalStateException("HTTP ${response.status} reading ${url(key)}")
        }
    }

    /** The part of a whole [value] that [range] ("bytes=10-19", "bytes=-8") asks for. */
    private fun partOf(value: ByteArray, range: String): ByteArray {
        val spec = range.removePrefix("bytes=")
        val from = spec.substringBefore('-')
        val to = spec.substringAfter('-')
        return if (from.isEmpty()) {
            value.copyOfRange(maxOf(0, value.size - to.toInt()), value.size)
        } else {
            val start = from.toLong().coerceAtMost(value.size.toLong()).toInt()
            val end = if (to.isEmpty()) value.size else (to.toLong() + 1).coerceAtMost(value.size.toLong()).toInt()
            value.copyOfRange(start, maxOf(start, end))
        }
    }

    override suspend fun get(key: String): ByteArray? = request(key, null)

    override suspend fun getRange(key: String, offset: Long, length: Int): ByteArray? =
        if (length <= 0) ByteArray(0) else request(key, "bytes=$offset-${offset + length - 1}")

    override suspend fun getSuffix(key: String, length: Int): ByteArray? = request(key, "bytes=-$length")

    companion object {
        /** The HTTPS address of an s3:// or gs:// one (public buckets), any other as it is. */
        fun httpUrlOf(url: String): String = org.molap.io.httpUrlOf(url)

        private fun encodePathSegment(segment: String): String = buildString {
            for (byte in segment.encodeToByteArray()) {
                val c = byte.toInt() and 0xff
                if (c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c.toChar() in "-._~") {
                    append(c.toChar())
                } else {
                    append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
                }
            }
        }
    }
}
