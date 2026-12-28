/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import org.molap.dataframe.mapInParallel

internal actual fun charsOf(string: String): CharArray {
    val n = string.length
    if (n < PARALLEL_SPLIT || Runtime.getRuntime().availableProcessors() < 2) return string.toCharArray()
    val chars = CharArray(n)
    (0 until PARALLEL_CHUNKS).toList().mapInParallel { k ->
        val from = (k.toLong() * n / PARALLEL_CHUNKS).toInt()
        string.toCharArray(chars, from, from, ((k + 1).toLong() * n / PARALLEL_CHUNKS).toInt())
    }
    return chars
}
