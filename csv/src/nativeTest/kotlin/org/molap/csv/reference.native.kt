/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.strtod

// The C library's strtod rounds correctly (macOS, glibc), independently of Kotlin's own parsing
@OptIn(ExperimentalForeignApi::class)
actual fun correctlyRounded(text: String): Double = strtod(text, null)
