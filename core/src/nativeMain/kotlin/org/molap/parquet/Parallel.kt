/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

/** On one thread, as in the browser (to parallelize with coroutines if it matters on iOS). */
internal actual fun <T, R> parallelMap(items: List<T>, transform: (T) -> R): List<R> = items.map(transform)

internal actual fun plainInts(bytes: ByteArray, position: Int, count: Int, out: IntArray, offset: Int) = Plain.intsBytewise(bytes, position, count, out, offset)
internal actual fun plainLongs(bytes: ByteArray, position: Int, count: Int, out: LongArray, offset: Int) = Plain.longsBytewise(bytes, position, count, out, offset)
internal actual fun plainFloats(bytes: ByteArray, position: Int, count: Int, out: FloatArray, offset: Int) = Plain.floatsBytewise(bytes, position, count, out, offset)
internal actual fun plainDoubles(bytes: ByteArray, position: Int, count: Int, out: DoubleArray, offset: Int) = Plain.doublesBytewise(bytes, position, count, out, offset)
