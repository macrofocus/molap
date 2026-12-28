/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

/** [transform] applied to each of [items], in parallel on the platforms with threads (the JVM), the results in order. */
internal expect fun <T, R> parallelMap(items: List<T>, transform: (T) -> R): List<R>

/** Little-endian numbers of [bytes] from [position] into [out] from [offset] (bounds checked by the caller). */
internal expect fun plainInts(bytes: ByteArray, position: Int, count: Int, out: IntArray, offset: Int)
internal expect fun plainLongs(bytes: ByteArray, position: Int, count: Int, out: LongArray, offset: Int)
internal expect fun plainFloats(bytes: ByteArray, position: Int, count: Int, out: FloatArray, offset: Int)
internal expect fun plainDoubles(bytes: ByteArray, position: Int, count: Int, out: DoubleArray, offset: Int)
