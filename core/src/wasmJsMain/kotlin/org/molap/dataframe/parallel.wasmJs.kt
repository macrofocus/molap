/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

actual fun <T, R> List<T>.mapInParallel(transform: (T) -> R): List<R> = map(transform)

internal actual val parallelProcessors: Int get() = 1
internal actual fun memoryOfThreads(hold: Long): Long = 0L
internal actual val columnsGatheredAtOnce: Boolean get() = false

internal actual fun firstRunOf(work: Any): Boolean = false

internal actual fun warmUp(from: Int, to: Int, size: Int, block: RowBlock, key: Any): Int = from


internal actual fun sortedByString(strings: List<String>): IntArray = strings.indices.sortedWith { a, b -> strings[a].compareTo(strings[b]) }.toIntArray()
