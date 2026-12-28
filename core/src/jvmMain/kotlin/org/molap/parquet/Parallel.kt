/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

/** On the common fork-join pool. */
internal actual fun <T, R> parallelMap(items: List<T>, transform: (T) -> R): List<R> =
    if (items.size < 2) items.map(transform) else items.parallelStream().map { transform(it) }.toList()

// Bulk copies through a little-endian view of the bytes
private fun le(bytes: ByteArray, position: Int, length: Int) = java.nio.ByteBuffer.wrap(bytes, position, length).order(java.nio.ByteOrder.LITTLE_ENDIAN)
internal actual fun plainInts(bytes: ByteArray, position: Int, count: Int, out: IntArray, offset: Int) { le(bytes, position, count * 4).asIntBuffer().get(out, offset, count) }
internal actual fun plainLongs(bytes: ByteArray, position: Int, count: Int, out: LongArray, offset: Int) { le(bytes, position, count * 8).asLongBuffer().get(out, offset, count) }
internal actual fun plainFloats(bytes: ByteArray, position: Int, count: Int, out: FloatArray, offset: Int) { le(bytes, position, count * 4).asFloatBuffer().get(out, offset, count) }
internal actual fun plainDoubles(bytes: ByteArray, position: Int, count: Int, out: DoubleArray, offset: Int) { le(bytes, position, count * 8).asDoubleBuffer().get(out, offset, count) }
