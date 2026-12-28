/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.io

import org.molap.platform.Monitor
import org.molap.platform.lock
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/**
 * Bytes that can be read at any position without reading what comes before: a file, an array, a part of a zip, or a
 * document on a web server answering HTTP range requests. The readers of the documents (zip, Parquet) read through it
 * only what they need: the end of a zip, the footer of a Parquet file, the pages of the columns used.
 *
 * Reading may suspend (a fetch, a Blob of the browser). A [synchronous][isSynchronous] source never does: what reads
 * from it can then be run to completion at once with [runNow], from code that cannot suspend (a data frame).
 *
 * @author Luc Girardin
 */
interface RandomAccessSource : AutoCloseable {
    /** The number of bytes. */
    val size: Long

    /** Whether [read] completes without suspending, so that reading from this source can be [run now][runNow]. */
    val isSynchronous: Boolean get() = false

    /** The [length] bytes at [offset]; fewer only at the end of the source. */
    suspend fun read(offset: Long, length: Int): ByteArray

    override fun close() {}
}

/**
 * An array (or a part of it) as a [RandomAccessSource].
 *
 * @author Luc Girardin
 */
class ByteArraySource(private val bytes: ByteArray, private val from: Int = 0, private val to: Int = bytes.size) : RandomAccessSource {
    override val size: Long get() = (to - from).toLong()

    override val isSynchronous: Boolean get() = true

    override suspend fun read(offset: Long, length: Int): ByteArray = readNow(offset, length)

    /** The bytes from [offset], [length] of them or fewer at the end. */
    fun readNow(offset: Long, length: Int): ByteArray {
        require(offset >= 0 && offset <= size) { "Offset $offset out of 0..$size" }
        val start = from + offset.toInt()
        return bytes.copyOfRange(start, minOf(to, start + length))
    }
}

/**
 * The part of [source] from [offset] of [size] bytes, such as a stored entry of a zip.
 *
 * @author Luc Girardin
 */
class SliceSource(private val source: RandomAccessSource, private val offset: Long, override val size: Long) : RandomAccessSource {
    override val isSynchronous: Boolean get() = source.isSynchronous

    override suspend fun read(offset: Long, length: Int): ByteArray {
        require(offset >= 0 && offset <= size) { "Offset $offset out of 0..$size" }
        return source.read(this.offset + offset, minOf(length.toLong(), size - offset).toInt())
    }
}

/**
 * Keeps the ranges read from [source] (up to [capacity] bytes, the oldest dropped first), and reads a range that lies
 * within a kept one from memory: the end of a document is read once, then its zip directory and Parquet footers taken
 * from it. Used for the sources where each read is costly (HTTP).
 *
 * @author Luc Girardin
 */
class CachedSource(private val source: RandomAccessSource, private val capacity: Long = 16L shl 20) : RandomAccessSource {
    private class Block(val offset: Long, val bytes: ByteArray)

    // Read by the columns loaded in parallel: locked (never suspending, as runNow
    // needs), but not while reading
    private val blocks = ArrayDeque<Block>()
    private val blocksMonitor = Monitor()
    private var cached = 0L

    override val size: Long get() = source.size

    override val isSynchronous: Boolean get() = source.isSynchronous

    override suspend fun read(offset: Long, length: Int): ByteArray {
        val end = minOf(size, offset + length)
        lock(blocksMonitor) {
            for (block in blocks) {
                if (offset >= block.offset && end <= block.offset + block.bytes.size) {
                    val start = (offset - block.offset).toInt()
                    return block.bytes.copyOfRange(start, start + (end - offset).toInt())
                }
            }
        }
        val bytes = source.read(offset, length)
        lock(blocksMonitor) {
            blocks.addLast(Block(offset, bytes))
            cached += bytes.size
            while (cached > capacity && blocks.size > 1) cached -= blocks.removeFirst().bytes.size
        }
        return bytes
    }

    /** Reads [length] bytes at [offset] ahead, kept for the reads that follow. */
    suspend fun prefetch(offset: Long, length: Int) {
        read(offset, length)
    }

    override fun close() = source.close()
}

/**
 * Reads the [ranges] (offset to length) of [source], merging those closer than [gap] bytes into one read: fewer
 * requests to a web server for the column chunks of a row group, which lie next to each other. From a
 * [synchronous][RandomAccessSource.isSynchronous] source (a file), the ranges of [gap] bytes or more are read on their
 * own, into arrays of their own rather than copied out of a merged read.
 */
suspend fun RandomAccessSource.readRanges(ranges: List<Pair<Long, Int>>, gap: Int = 64 shl 10): List<ByteArray> {
    if (ranges.isEmpty()) return emptyList()
    val order = ranges.indices.sortedBy { ranges[it].first }
    val result = arrayOfNulls<ByteArray>(ranges.size)
    var i = 0
    while (i < order.size) {
        val start = ranges[order[i]].first
        var end = start + ranges[order[i]].second
        var j = i + 1
        val alone = isSynchronous && ranges[order[i]].second >= gap
        while (!alone && j < order.size && !(isSynchronous && ranges[order[j]].second >= gap) && ranges[order[j]].first <= end + gap && ranges[order[j]].first + ranges[order[j]].second - start <= Int.MAX_VALUE) {
            end = maxOf(end, ranges[order[j]].first + ranges[order[j]].second)
            j++
        }
        val bytes = read(start, (end - start).toInt())
        for (k in i until j) {
            val (offset, length) = ranges[order[k]]
            val from = (offset - start).toInt()
            result[order[k]] = if (from == 0 && length == bytes.size) bytes else bytes.copyOfRange(from, minOf(bytes.size, from + length))
        }
        i = j
    }
    @Suppress("UNCHECKED_CAST")
    return result.toList() as List<ByteArray>
}

/**
 * Thrown by [runNow] when what it runs suspends: it reads from a source that is not [synchronous][RandomAccessSource.isSynchronous].
 *
 * @author Luc Girardin
 */
class SuspendedException : IllegalStateException("The reading suspended: the source is not synchronous")

/**
 * Runs [block] to completion at once and returns its result, for code that cannot suspend reading from a
 * [synchronous][RandomAccessSource.isSynchronous] source: its suspending functions then never suspend. Throws
 * [SuspendedException] if [block] suspends.
 */
fun <T> runNow(block: suspend () -> T): T {
    var outcome: Result<T>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { outcome = it })
    return (outcome ?: throw SuspendedException()).getOrThrow()
}

/**
 * Bytes written one after another, which can be [patched][patch] where already written: a zip writes the sizes and CRC
 * of an entry in its header once the entry is written.
 *
 * @author Luc Girardin
 */
interface RandomAccessSink : AutoCloseable {
    /** The number of bytes written so far: the position of the next. */
    val position: Long

    /** Writes the bytes from [offset], [length] of them. */
    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset)

    /** Overwrites the bytes written at [at] with [bytes]. */
    fun patch(at: Long, bytes: ByteArray)

    override fun close() {}
}

/**
 * A [RandomAccessSink] in memory, up to 2 GB.
 *
 * @author Luc Girardin
 */
class ByteArraySink(initialCapacity: Int = 1 shl 16) : RandomAccessSink {
    private var buffer = ByteArray(maxOf(16, initialCapacity))
    private var size = 0

    override val position: Long get() = size.toLong()

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        ensure(length)
        bytes.copyInto(buffer, size, offset, offset + length)
        size += length
    }

    /** Writes the lower 8 bits of [byte]. */
    fun write(byte: Int) {
        ensure(1)
        buffer[size++] = byte.toByte()
    }

    override fun patch(at: Long, bytes: ByteArray) {
        require(at >= 0 && at + bytes.size <= size) { "Patch out of the written bytes" }
        bytes.copyInto(buffer, at.toInt())
    }

    private fun ensure(extra: Int) {
        val needed = size.toLong() + extra
        require(needed <= Int.MAX_VALUE - 8) { "More than 2 GB in memory: write to a file" }
        if (needed > buffer.size) buffer = buffer.copyOf(maxOf(needed, minOf(Int.MAX_VALUE - 8L, buffer.size * 2L)).toInt())
    }

    /** A copy of the bytes written. */
    fun toByteArray(): ByteArray = buffer.copyOf(size)

    /** The bytes written, into [sink], without a copy of them first. */
    internal fun writeTo(sink: RandomAccessSink) = sink.write(buffer, 0, size)

    /** Room made for [extra] more bytes at once (rather than as they come, doubling the array each time). */
    internal fun reserve(extra: Long) {
        if (size + extra <= Int.MAX_VALUE - 8) ensure(extra.toInt())
    }
}
