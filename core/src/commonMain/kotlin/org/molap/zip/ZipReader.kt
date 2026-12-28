/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zip

import org.molap.compression.Crc32
import org.molap.compression.Inflate
import org.molap.io.LittleEndian
import org.molap.io.RandomAccessSource
import org.molap.io.SliceSource
import org.molap.platform.Monitor
import org.molap.platform.lock

/**
 * An entry of a zip archive, as described by its central directory.
 *
 * @author Luc Girardin
 */
class ZipEntry(
    val name: String,
    /** [ZipFormat.STORED] or [ZipFormat.DEFLATED] (others cannot be read). */
    val method: Int,
    val crc: Int,
    val compressedSize: Long,
    val size: Long,
    /** Where the local header of the entry starts. */
    val localHeaderOffset: Long,
) {
    /** Whether the entry is a folder. */
    val isDirectory: Boolean get() = name.endsWith("/")

    override fun toString(): String = "$name ($size bytes${if (method == ZipFormat.DEFLATED) ", deflated" else ""})"
}

/**
 * Thrown when an entry is compressed with a method other than stored or deflated.
 *
 * @author Luc Girardin
 */
class UnsupportedZipMethodException(name: String, method: Int) : IllegalArgumentException("The entry $name is compressed with method $method")

/**
 * Reads a zip archive from a [RandomAccessSource], reading only its end (the central directory) to [open] it, then
 * only the entries asked for. A stored entry can be read in parts through [source] without being read whole, as the
 * Parquet tables of a document are. Zip64 archives (above 4 GB, or above 65,535 entries) are read as well.
 *
 * @author Luc Girardin
 */
class ZipReader private constructor(private val source: RandomAccessSource, val entries: List<ZipEntry>) : AutoCloseable {
    private val byName: Map<String, ZipEntry> = entries.associateBy { it.name }
    // Read by the columns loaded in parallel: locked (never suspending, as runNow
    // needs), but not while reading
    private val dataOffsets = HashMap<String, Long>()
    private val offsetsMonitor = Monitor()

    /** The entry [name], null if there is none. */
    operator fun get(name: String): ZipEntry? = byName[name]

    /** Whether there is an entry [name]. */
    operator fun contains(name: String): Boolean = name in byName

    /** Where the data of [entry] starts, after its local header (read once). */
    suspend fun dataOffset(entry: ZipEntry): Long {
        lock(offsetsMonitor) { dataOffsets[entry.name] }?.let { return it }
        val header = source.read(entry.localHeaderOffset, ZipFormat.LOCAL_HEADER_SIZE)
        require(header.size == ZipFormat.LOCAL_HEADER_SIZE && LittleEndian.int(header, 0) == ZipFormat.LOCAL_HEADER) { "Damaged zip archive: no local header for ${entry.name}" }
        val offset = entry.localHeaderOffset + ZipFormat.LOCAL_HEADER_SIZE + LittleEndian.short(header, 26) + LittleEndian.short(header, 28)
        lock(offsetsMonitor) { dataOffsets[entry.name] = offset }
        return offset
    }

    /**
     * The content of [entry], inflated if deflated, its CRC checked. The sizes of the directory are not trusted:
     * no more is read than the archive has, nor inflated than [limit].
     *
     * @throws org.molap.compression.InflateLimitException when the entry inflates to more than [limit] bytes
     */
    suspend fun read(entry: ZipEntry, limit: Int = Inflate.DEFAULT_LIMIT): ByteArray {
        require(entry.compressedSize <= Int.MAX_VALUE - 8) { "The entry ${entry.name} is too large to be read whole: read it through source()" }
        val offset = dataOffset(entry)
        require(entry.compressedSize >= 0 && offset + entry.compressedSize <= source.size) { "Damaged zip archive: ${entry.name} goes past its end" }
        val data = source.read(offset, entry.compressedSize.toInt())
        require(data.size.toLong() == entry.compressedSize) { "Truncated zip archive: ${entry.name}" }
        val content = when (entry.method) {
            ZipFormat.STORED -> data
            ZipFormat.DEFLATED -> Inflate.inflateRaw(data, 0, data.size, entry.size.coerceIn(0, Int.MAX_VALUE.toLong()).toInt(), limit)
            else -> throw UnsupportedZipMethodException(entry.name, entry.method)
        }
        require(Crc32.of(content) == entry.crc) { "Damaged entry ${entry.name}" }
        return content
    }

    /** The content of the entry [name], or null if there is none. */
    suspend fun read(name: String): ByteArray? = byName[name]?.let { read(it) }

    /**
     * The stored [entry] as a source of its own, read in parts as needed (its CRC is not checked). A deflated entry is
     * read whole first.
     */
    suspend fun source(entry: ZipEntry): RandomAccessSource = when (entry.method) {
        ZipFormat.STORED -> {
            val offset = dataOffset(entry)
            require(entry.size >= 0 && offset + entry.size <= source.size) { "Damaged zip archive: ${entry.name} goes past its end" }
            SliceSource(source, offset, entry.size)
        }
        else -> org.molap.io.ByteArraySource(read(entry))
    }

    override fun close() = source.close()

    companion object {
        /** Whether [bytes] start as a zip archive (a local header, or an empty archive). */
        fun isZip(bytes: ByteArray): Boolean = bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() &&
            ((bytes[2] == 3.toByte() && bytes[3] == 4.toByte()) || (bytes[2] == 5.toByte() && bytes[3] == 6.toByte()))

        /**
         * Reads the central directory of the archive in [source]: its last 64 KB (enough for the end records and the
         * directory of a document), then the directory if it starts before.
         */
        suspend fun open(source: RandomAccessSource): ZipReader {
            val size = source.size
            require(size >= ZipFormat.END_SIZE) { "Not a zip archive" }
            val tailLength = minOf(size, (ZipFormat.END_SIZE + 0xffff + ZipFormat.ZIP64_LOCATOR_SIZE + ZipFormat.ZIP64_END_SIZE).toLong() + 4096).toInt()
            val tailOffset = size - tailLength
            val tail = source.read(tailOffset, tailLength)
            val end = (tail.size - ZipFormat.END_SIZE downTo 0).firstOrNull {
                LittleEndian.int(tail, it) == ZipFormat.END && it + ZipFormat.END_SIZE + LittleEndian.short(tail, it + 20) <= tail.size
            } ?: throw IllegalArgumentException("Not a zip archive")
            var count = LittleEndian.short(tail, end + 10).toLong()
            var directorySize = LittleEndian.uint(tail, end + 12)
            var directoryOffset = LittleEndian.uint(tail, end + 16)
            val locator = end - ZipFormat.ZIP64_LOCATOR_SIZE
            if (locator >= 0 && LittleEndian.int(tail, locator) == ZipFormat.ZIP64_LOCATOR) {
                val zip64End = LittleEndian.long(tail, locator + 8)
                val record = if (zip64End >= tailOffset && zip64End - tailOffset + ZipFormat.ZIP64_END_SIZE <= tail.size) {
                    tail.copyOfRange((zip64End - tailOffset).toInt(), (zip64End - tailOffset).toInt() + ZipFormat.ZIP64_END_SIZE)
                } else {
                    source.read(zip64End, ZipFormat.ZIP64_END_SIZE)
                }
                require(LittleEndian.int(record, 0) == ZipFormat.ZIP64_END) { "Damaged Zip64 archive" }
                count = LittleEndian.long(record, 32)
                directorySize = LittleEndian.long(record, 40)
                directoryOffset = LittleEndian.long(record, 48)
            }
            require(directorySize <= Int.MAX_VALUE && directoryOffset + directorySize <= size) { "Damaged zip archive" }
            val directory = if (directoryOffset >= tailOffset) {
                tail.copyOfRange((directoryOffset - tailOffset).toInt(), (directoryOffset - tailOffset + directorySize).toInt())
            } else {
                source.read(directoryOffset, directorySize.toInt())
            }
            return ZipReader(source, readDirectory(directory, count))
        }

        private fun readDirectory(directory: ByteArray, count: Long): List<ZipEntry> {
            val entries = ArrayList<ZipEntry>(minOf(count, 1L shl 16).toInt())
            var at = 0
            for (i in 0 until count) {
                require(at + ZipFormat.CENTRAL_HEADER_SIZE <= directory.size && LittleEndian.int(directory, at) == ZipFormat.CENTRAL_HEADER) { "Damaged zip archive" }
                val method = LittleEndian.short(directory, at + 10)
                val crc = LittleEndian.int(directory, at + 16)
                var compressedSize = LittleEndian.uint(directory, at + 20)
                var size = LittleEndian.uint(directory, at + 24)
                val nameLength = LittleEndian.short(directory, at + 28)
                val extraLength = LittleEndian.short(directory, at + 30)
                val commentLength = LittleEndian.short(directory, at + 32)
                var localOffset = LittleEndian.uint(directory, at + 42)
                val name = directory.decodeToString(at + ZipFormat.CENTRAL_HEADER_SIZE, at + ZipFormat.CENTRAL_HEADER_SIZE + nameLength)
                // The Zip64 extra field holds, in this order, those of the sizes and offset that are 0xFFFFFFFF
                var extra = at + ZipFormat.CENTRAL_HEADER_SIZE + nameLength
                val extraEnd = extra + extraLength
                while (extra + 4 <= extraEnd) {
                    val id = LittleEndian.short(directory, extra)
                    val length = LittleEndian.short(directory, extra + 2)
                    if (id == ZipFormat.ZIP64_EXTRA) {
                        var field = extra + 4
                        if (size == ZipFormat.MAX_32) size = LittleEndian.long(directory, field).also { field += 8 }
                        if (compressedSize == ZipFormat.MAX_32) compressedSize = LittleEndian.long(directory, field).also { field += 8 }
                        if (localOffset == ZipFormat.MAX_32) localOffset = LittleEndian.long(directory, field)
                    }
                    extra += 4 + length
                }
                entries += ZipEntry(name, method, crc, compressedSize, size, localOffset)
                at = extraEnd + commentLength
            }
            return entries
        }
    }
}
