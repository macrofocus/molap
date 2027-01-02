/*
 * Copyright (c) 2027 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalForeignApi::class)

package org.molap.api.c

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.FILE

/** Opens the file at [path] in the [mode] of `fopen`; null on an error, which `errno` tells. */
internal expect fun openFile(path: String, mode: String): CPointer<FILE>?
