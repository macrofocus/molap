/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zip

import org.molap.compression.Crc32
import org.molap.compression.Deflate
import org.molap.io.ByteBuilder
import org.molap.io.LittleEndian
import org.molap.io.RandomAccessSink

/**
 * The constants of the zip format (APPNOTE.TXT 6.3.10).
 *
 * @author Luc Girardin
 */
object ZipFormat {
    /** The signature of the header before the data of an entry. */
    const val LOCAL_HEADER = 0x04034b50
    /** The signature of the header of an entry in the central directory. */
    const val CENTRAL_HEADER = 0x02014b50
    /** The signature of the end of the central directory. */
    const val END = 0x06054b50
    /** The signature of the end of the central directory of Zip64. */
    const val ZIP64_END = 0x06064b50
    /** The signature of the locator of the end of the central directory of Zip64. */
    const val ZIP64_LOCATOR = 0x07064b50

    /** The size of a local header, without its name and extra fields. */
    const val LOCAL_HEADER_SIZE = 30
    /** The size of a header of the central directory, without its name, extra fields and comment. */
    const val CENTRAL_HEADER_SIZE = 46
    /** The size of the end of the central directory, without its comment. */
    const val END_SIZE = 22
    /** The size of the end of the central directory of Zip64, without its extensible data. */
    const val ZIP64_END_SIZE = 56
    /** The size of the locator of the end of the central directory of Zip64. */
    const val ZIP64_LOCATOR_SIZE = 20

    /** The method of the entries that are not compressed. */
    const val STORED = 0
    /** The method of the entries compressed by Deflate. */
    const val DEFLATED = 8

    /** The extra field of the 64-bit sizes and offsets. */
    const val ZIP64_EXTRA = 0x0001

    /**
     * The extra field that only pads (as Android's zipalign writes): reserves in a local header the room of a Zip64
     * extra field, which replaces it if the entry turns out larger than 4 GB.
     */
    const val PADDING_EXTRA = 0xD935

    /** The value of a 32-bit field whose real value is in the Zip64 fields. */
    const val MAX_32 = 0xffffffffL
    /** The value of a 16-bit field whose real value is in the Zip64 fields. */
    const val MAX_16 = 0xffff

    /** Bit 11: the names are UTF-8. */
    const val UTF8_NAMES = 0x0800

    /** 1 January 1980, the earliest date of the format: documents do not depend on when they were saved. */
    const val DOS_DATE = (1 shl 5) or 1
}

/**
 * Writes a zip archive of **stored** entries to a [RandomAccessSink]: the entries of a document, whose Parquet tables
 * compress their own pages, can then be read in parts without being read whole. The sizes and CRC of an entry streamed
 * with [add] are written in its local header once it is written. Zip64 records are written only where needed (an entry
 * or the archive above 4 GB, above 65,535 entries), so that the archives of ordinary documents open in any tool. An
 * entry whose content is in memory can also be compressed (DEFLATE, [addDeflated]), as the parts of an Excel workbook
 * are.
 *
 * @author Luc Girardin
 */
class ZipWriter(private val sink: RandomAccessSink) : AutoCloseable {
    private class Written(
        val name: ByteArray,
        val crc: Int,
        val size: Long,
        val localHeaderOffset: Long,
        val unixMode: Int?,
        val method: Int = ZipFormat.STORED,
        val compressedSize: Long = size,
    )

    private val written = ArrayList<Written>()
    private val names = HashSet<String>()
    private var finished = false

    /**
     * Adds the entry [name] with [content]; with [unixMode] (such as `0b111_101_101`, rwxr-xr-x), the permissions of the
     * file where it is unpacked on Unix (the scripts of a project, gradlew).
     */
    fun add(name: String, content: ByteArray, unixMode: Int?) {
        add(name, unixMode) { it.write(content) }
    }

    /** Adds the entry [name] with [content]. */
    fun add(name: String, content: ByteArray) = add(name, content, null)

    /**
     * Adds the entry [name] with [content] compressed with DEFLATE at [level] (1, fastest, to 9, smallest; 0 stores it),
     * stored all the same when compressing does not make it smaller. A name of its own: an `add(name, content, Int)`
     * would take the calls of [add] with Unix permissions.
     */
    fun addDeflated(name: String, content: ByteArray, level: Int) {
        if (level <= 0) return add(name, content)
        val compressed = Deflate.deflateRaw(content, level = level.coerceAtMost(9))
        if (compressed.size >= content.size) return add(name, content)
        check(!finished) { "The archive is finished" }
        require(names.add(name)) { "Duplicate entry $name" }
        val nameBytes = name.encodeToByteArray()
        require(nameBytes.size <= ZipFormat.MAX_16) { "Name too long: $name" }
        val headerOffset = sink.position
        // In memory, so smaller than 4 GB: the sizes in 32 bits
        val crc = Crc32.update(0, content, 0, content.size)
        val header = ByteBuilder(ZipFormat.LOCAL_HEADER_SIZE + nameBytes.size)
            .int(ZipFormat.LOCAL_HEADER).short(20).short(ZipFormat.UTF8_NAMES).short(ZipFormat.DEFLATED).short(0).short(ZipFormat.DOS_DATE)
            .int(crc).int(compressed.size).int(content.size).short(nameBytes.size).short(0)
            .bytes(nameBytes)
        sink.write(header.buffer(), 0, header.size)
        sink.write(compressed, 0, compressed.size)
        written += Written(nameBytes, crc, content.size.toLong(), headerOffset, null, ZipFormat.DEFLATED, compressed.size.toLong())
    }

    /**
     * Adds the entry [name], whose content [write] writes to the sink it is given, without having to know its size
     * beforehand (it can be larger than 4 GB).
     */
    fun add(name: String, write: (RandomAccessSink) -> Unit) = add(name, null, write)

    /** Adds the entry [name] as [add] does, with the Unix permissions [unixMode] when not null. */
    fun add(name: String, unixMode: Int?, write: (RandomAccessSink) -> Unit) {
        check(!finished) { "The archive is finished" }
        require(names.add(name)) { "Duplicate entry $name" }
        val nameBytes = name.encodeToByteArray()
        require(nameBytes.size <= ZipFormat.MAX_16) { "Name too long: $name" }
        val headerOffset = sink.position
        // The local header, with a padding extra field large enough for the Zip64 sizes
        val header = ByteBuilder(ZipFormat.LOCAL_HEADER_SIZE + nameBytes.size + 20)
            .int(ZipFormat.LOCAL_HEADER).short(20).short(ZipFormat.UTF8_NAMES).short(ZipFormat.STORED).short(0).short(ZipFormat.DOS_DATE)
            .int(0).int(0).int(0).short(nameBytes.size).short(20)
            .bytes(nameBytes)
            .short(ZipFormat.PADDING_EXTRA).short(16).long(0).long(0)
        sink.write(header.buffer(), 0, header.size)
        val entry = EntrySink(sink)
        write(entry)
        val size = entry.size
        // The CRC and sizes, in 32 bits or, above 4 GB, in the Zip64 extra field that replaces the padding
        val patch = ByteArray(12)
        LittleEndian.putInt(patch, 0, entry.crc)
        if (size >= ZipFormat.MAX_32) {
            LittleEndian.putInt(patch, 4, -1)
            LittleEndian.putInt(patch, 8, -1)
            sink.patch(headerOffset + 14, patch)
            val zip64 = ByteArray(20)
            LittleEndian.putShort(zip64, 0, ZipFormat.ZIP64_EXTRA)
            LittleEndian.putShort(zip64, 2, 16)
            LittleEndian.putLong(zip64, 4, size)
            LittleEndian.putLong(zip64, 12, size)
            sink.patch(headerOffset + ZipFormat.LOCAL_HEADER_SIZE + nameBytes.size, zip64)
            sink.patch(headerOffset + 4, byteArrayOf(45, 0))
        } else {
            LittleEndian.putInt(patch, 4, size.toInt())
            LittleEndian.putInt(patch, 8, size.toInt())
            sink.patch(headerOffset + 14, patch)
        }
        written += Written(nameBytes, entry.crc, size, headerOffset, unixMode)
    }

    /** Writes the central directory and the end records. */
    fun finish() {
        if (finished) return
        finished = true
        val directoryOffset = sink.position
        for (entry in written) {
            val sizeIs64 = entry.size >= ZipFormat.MAX_32 || entry.compressedSize >= ZipFormat.MAX_32
            val offsetIs64 = entry.localHeaderOffset >= ZipFormat.MAX_32
            val extraLength = if (sizeIs64 || offsetIs64) 4 + (if (sizeIs64) 16 else 0) + (if (offsetIs64) 8 else 0) else 0
            val version = if (extraLength > 0) 45 else 20
            val header = ByteBuilder(ZipFormat.CENTRAL_HEADER_SIZE + entry.name.size + extraLength)
                // Made by Unix (3) when the entry has permissions, which the external attributes then hold
                .int(ZipFormat.CENTRAL_HEADER).short(if (entry.unixMode != null) (3 shl 8) or version else version).short(version)
                .short(ZipFormat.UTF8_NAMES).short(entry.method)
                .short(0).short(ZipFormat.DOS_DATE).int(entry.crc)
                .int(if (sizeIs64) -1 else entry.compressedSize.toInt()).int(if (sizeIs64) -1 else entry.size.toInt())
                .short(entry.name.size).short(extraLength).short(0).short(0).short(0)
                .int(entry.unixMode?.let { (it or 0x8000) shl 16 } ?: 0)
                .int(if (offsetIs64) -1 else entry.localHeaderOffset.toInt())
                .bytes(entry.name)
            if (extraLength > 0) {
                header.short(ZipFormat.ZIP64_EXTRA).short(extraLength - 4)
                if (sizeIs64) header.long(entry.size).long(entry.compressedSize)
                if (offsetIs64) header.long(entry.localHeaderOffset)
            }
            sink.write(header.buffer(), 0, header.size)
        }
        val directorySize = sink.position - directoryOffset
        val count = written.size.toLong()
        val zip64 = count > ZipFormat.MAX_16 || directorySize >= ZipFormat.MAX_32 || directoryOffset >= ZipFormat.MAX_32
        val end = ByteBuilder(ZipFormat.ZIP64_END_SIZE + ZipFormat.ZIP64_LOCATOR_SIZE + ZipFormat.END_SIZE)
        if (zip64) {
            val zip64EndOffset = sink.position
            end.int(ZipFormat.ZIP64_END).long((ZipFormat.ZIP64_END_SIZE - 12).toLong()).short(45).short(45).int(0).int(0)
                .long(count).long(count).long(directorySize).long(directoryOffset)
            end.int(ZipFormat.ZIP64_LOCATOR).int(0).long(zip64EndOffset).int(1)
        }
        end.int(ZipFormat.END).short(0).short(0)
            .short(if (zip64) ZipFormat.MAX_16 else count.toInt()).short(if (zip64) ZipFormat.MAX_16 else count.toInt())
            .int(if (zip64) -1 else directorySize.toInt()).int(if (zip64) -1 else directoryOffset.toInt()).short(0)
        sink.write(end.buffer(), 0, end.size)
    }

    /** Finishes the archive and closes the sink. */
    override fun close() {
        finish()
        sink.close()
    }

    /** The content of an entry being written: counted and checksummed, and patchable within the entry only. */
    private class EntrySink(private val sink: RandomAccessSink) : RandomAccessSink {
        private val start = sink.position
        var crc = 0
            private set

        val size: Long get() = sink.position - start

        override val position: Long get() = sink.position - start

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            crc = Crc32.update(crc, bytes, offset, length)
            sink.write(bytes, offset, length)
        }

        /** Patching would invalidate the CRC computed so far: entries are written in order. */
        override fun patch(at: Long, bytes: ByteArray) {
            throw UnsupportedOperationException("The entries of a zip are written in order")
        }
    }
}
