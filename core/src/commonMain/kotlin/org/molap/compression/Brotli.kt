/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

/**
 * Brotli (RFC 7932) in common code: the BROTLI codec of Parquet, both ways.
 *
 * @author Luc Girardin
 */
object Brotli {
    /** Compresses bytes[offset, offset + length) at [quality] 0 (fastest) .. 11 (smallest), with a window of 2^[windowBits] bytes. */
    fun compress(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, quality: Int = 5, windowBits: Int = 22): ByteArray =
        BrotliEncoder.compress(bytes, offset, length, quality.coerceIn(0, 11), windowBits.coerceIn(10, 24))

    /** Decompresses the Brotli stream in bytes[offset, offset + length), of [size] bytes once decompressed if known (0 otherwise). */
    fun decompress(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, size: Int = 0): ByteArray =
        BrotliDecoder.decompress(bytes, offset, length, size)
}
