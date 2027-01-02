/*
 * Copyright (c) 2027 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalForeignApi::class)

package org.molap.api.c

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.FILE
import platform.posix.fopen

internal actual fun openFile(path: String, mode: String): CPointer<FILE>? = fopen(path, mode)
