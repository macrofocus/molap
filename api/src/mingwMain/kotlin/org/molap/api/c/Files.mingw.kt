/*
 * Copyright (c) 2027 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalForeignApi::class)

package org.molap.api.c

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.wcstr
import platform.posix.FILE
import platform.posix._wfopen

// fopen reads the path in the code page of the system, which has not the characters of every language
internal actual fun openFile(path: String, mode: String): CPointer<FILE>? = _wfopen(path.wcstr, mode.wcstr)
