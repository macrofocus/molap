/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.io

import java.io.File
import java.io.RandomAccessFile
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlinx.coroutines.future.await

/**
 * A file read at any position, synchronously (a blocking read is fine on the JVM): the columns of a document are read
 * from the file when first used. Positional reads, so that it can be read from several threads.
 *
 * @author Luc Girardin
 */
class FileSource(path: Path) : RandomAccessSource {
    constructor(file: File) : this(file.toPath())

    private val channel: FileChannel = FileChannel.open(path, StandardOpenOption.READ)

    override val size: Long = channel.size()

    override val isSynchronous: Boolean get() = true

    override suspend fun read(offset: Long, length: Int): ByteArray = readNow(offset, length)

    /** The bytes from [offset], [length] of them or fewer at the end of the file. */
    fun readNow(offset: Long, length: Int): ByteArray {
        require(offset in 0..size) { "Offset $offset out of 0..$size" }
        val buffer = ByteBuffer.allocate(minOf(length.toLong(), size - offset).toInt())
        var position = offset
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer, position)
            if (read < 0) break
            position += read
        }
        return if (buffer.hasRemaining()) buffer.array().copyOf(buffer.position()) else buffer.array()
    }

    override fun close() = channel.close()
}

/**
 * A file written through a buffer, whose bytes already written can be [patched][patch]: the documents are saved to a
 * file of any size, beyond the 2 GB of an array.
 *
 * @author Luc Girardin
 */
class FileSink(file: File, bufferSize: Int = 1 shl 20) : RandomAccessSink {
    private val output = RandomAccessFile(file, "rw").apply { setLength(0) }
    private val buffer = ByteArray(bufferSize)
    private var buffered = 0
    private var flushed = 0L

    override val position: Long get() = flushed + buffered

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (length > buffer.size - buffered) {
            flush()
            if (length >= buffer.size) {
                output.write(bytes, offset, length)
                flushed += length
                return
            }
        }
        bytes.copyInto(buffer, buffered, offset, offset + length)
        buffered += length
    }

    override fun patch(at: Long, bytes: ByteArray) {
        require(at >= 0 && at + bytes.size <= position) { "Patch out of the written bytes" }
        if (at >= flushed) {
            bytes.copyInto(buffer, (at - flushed).toInt())
        } else {
            flush()
            output.seek(at)
            output.write(bytes)
            output.seek(flushed)
        }
    }

    private fun flush() {
        if (buffered > 0) {
            output.write(buffer, 0, buffered)
            flushed += buffered
            buffered = 0
        }
    }

    override fun close() {
        flush()
        output.close()
    }
}

/**
 * An output stream written one byte after another, for the formats that never go back on what they wrote (a Parquet
 * file): [patch] is not supported.
 *
 * @author Luc Girardin
 */
class OutputStreamSink(private val output: java.io.OutputStream) : RandomAccessSink {
    override var position: Long = 0
        private set

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        output.write(bytes, offset, length)
        position += length
    }

    override fun patch(at: Long, bytes: ByteArray) {
        throw UnsupportedOperationException("An output stream cannot be patched")
    }
}

/**
 * A document on a web server read with HTTP range requests (206 Partial Content), as S3, GCS and static servers answer
 * them: only the parts needed are downloaded. A server answering a range with the whole document (200) has it
 * downloaded once and kept.
 *
 * Each answer must come from the document opened: the same size (Content-Range) and, when the server gives one, the
 * same ETag; a document replaced on the server while it is read fails rather than mixing its two versions. A server
 * that does not answer fails after [REQUEST_TIMEOUT] rather than hanging the window that reads it.
 *
 * @author Luc Girardin
 */
class HttpSource private constructor(
    private val client: HttpClient,
    private val uri: URI,
    override val size: Long,
    private val etag: String?,
) : RandomAccessSource {
    @Volatile private var whole: ByteArray? = null

    override suspend fun read(offset: Long, length: Int): ByteArray {
        require(offset in 0..size) { "Offset $offset out of 0..$size" }
        val end = minOf(size, offset + length)
        if (end == offset) return ByteArray(0)
        whole?.let { return it.copyOfRange(offset.toInt(), end.toInt()) }
        val request = HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT).header("Range", "bytes=$offset-${end - 1}").GET().build()
        val response = client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).await()
        val status = response.statusCode()
        if (status == 200 || status == 206) checkSameDocument(response)
        return when (status) {
            206 -> response.body().also {
                if (it.size != (end - offset).toInt()) throw java.io.IOException("$uri answered ${it.size} bytes for the range $offset-${end - 1}")
            }
            200 -> response.body().also {
                if (it.size.toLong() != size) throw java.io.IOException("$uri changed on the server while it was read: $size bytes when opened, ${it.size} now")
                whole = it
            }.copyOfRange(offset.toInt(), end.toInt())
            else -> throw java.io.IOException("HTTP $status reading $uri")
        }
    }

    private fun checkSameDocument(response: HttpResponse<*>) {
        val total = response.headers().firstValue("Content-Range").map { it.substringAfterLast('/') }.orElse(null)
        if (total != null && total != "*" && total.toLongOrNull() != size) {
            throw java.io.IOException("$uri changed on the server while it was read: $size bytes when opened, $total now")
        }
        val now = response.headers().firstValue("ETag").orElse(null)
        if (etag != null && now != null && now != etag) {
            throw java.io.IOException("$uri changed on the server while it was read (ETag $etag when opened, $now now)")
        }
    }

    companion object {
        /** How long a connection may take to open. */
        val CONNECT_TIMEOUT: java.time.Duration = java.time.Duration.ofSeconds(20)

        /** How long the server may take to answer a request (its headers; the body is then read as it comes). */
        val REQUEST_TIMEOUT: java.time.Duration = java.time.Duration.ofSeconds(60)

        private val defaultClient: HttpClient by lazy {
            HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(CONNECT_TIMEOUT).build()
        }

        /** Opens [url], whose size is asked with a HEAD request (or, without Content-Length, a range of one byte). */
        suspend fun open(url: String, client: HttpClient = defaultClient): HttpSource {
            val uri = URI(url)
            val head = client.sendAsync(HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT).method("HEAD", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding()).await()
            val length = head.headers().firstValueAsLong("Content-Length")
            if (head.statusCode() in 200..299 && length.isPresent) {
                return HttpSource(client, uri, length.asLong, head.headers().firstValue("ETag").orElse(null))
            }
            val probe = client.sendAsync(HttpRequest.newBuilder(uri).timeout(REQUEST_TIMEOUT).header("Range", "bytes=0-0").GET().build(), HttpResponse.BodyHandlers.discarding()).await()
            val size = probe.headers().firstValue("Content-Range").map { it.substringAfterLast('/').toLong() }
                .orElseThrow { java.io.IOException("No size for $url (HTTP ${probe.statusCode()})") }
            return HttpSource(client, uri, size, probe.headers().firstValue("ETag").orElse(null))
        }
    }
}
