/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

actual fun benchmarkSetting(name: String): String? = System.getenv(name)

actual fun benchmarkNanos(): Long = System.nanoTime()
