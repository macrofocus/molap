/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

/** The browser's CompressionStream is asynchronous: the common code is used. */
internal actual object PlatformCodecs {
    actual fun gzip(bytes: ByteArray, offset: Int, length: Int, level: Int): ByteArray? = null

    actual fun gunzip(bytes: ByteArray, offset: Int, length: Int, size: Int): ByteArray? = null
}
