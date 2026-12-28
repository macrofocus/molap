/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

/**
 * The faster implementations of a platform, when it has them: java.util.zip on the JVM (native zlib). Null where the
 * platform has none, and the common code ([Deflate], [Inflate]) is used.
 *
 * @author Luc Girardin
 */
internal expect object PlatformCodecs {
    fun gzip(bytes: ByteArray, offset: Int, length: Int, level: Int): ByteArray?

    fun gunzip(bytes: ByteArray, offset: Int, length: Int, size: Int): ByteArray?
}

/**
 * gzip compression and decompression, with the fastest implementation of the platform.
 *
 * @author Luc Girardin
 */
object Gzip {
    /** The bytes from [offset], [length] of them, compressed as gzip at the [level] (0 to 9). */
    fun compress(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, level: Int = 6): ByteArray =
        PlatformCodecs.gzip(bytes, offset, length, level) ?: Deflate.gzip(bytes, offset, length, level)

    /** Decompresses the gzip member(s) of bytes[offset, offset + length), of [size] bytes once decompressed if known. */
    fun decompress(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, size: Int = 0): ByteArray =
        PlatformCodecs.gunzip(bytes, offset, length, size) ?: Inflate.gunzip(if (offset == 0 && length == bytes.size) bytes else bytes.copyOfRange(offset, offset + length))
}
