/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package org.molap.dataframe

import kotlinx.cinterop.toKString
import kotlin.time.TimeSource

actual fun benchmarkSetting(name: String): String? = platform.posix.getenv(name)?.toKString()

private val start = TimeSource.Monotonic.markNow()

actual fun benchmarkNanos(): Long = start.elapsedNow().inWholeNanoseconds
