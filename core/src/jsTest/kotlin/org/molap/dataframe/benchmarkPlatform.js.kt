/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

// in the browser (the JS tests run in Karma): no settings, the benchmark not run
actual fun benchmarkSetting(name: String): String? = null

actual fun benchmarkNanos(): Long = (js("performance.now()") as Double * 1e6).toLong()
