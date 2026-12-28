/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zarr

import org.molap.io.BlobSource
import org.molap.io.blobSize
import org.molap.io.readBlob

/**
 * A Zarr hierarchy in the files of a folder of the user's in a browser (picked with `<input webkitdirectory>`, or
 * dropped on the page), each a Blob under its path in the folder ("zarr.json", "t2m/.zarray", "t2m/0.0.0"). A value is
 * read from the disk only when asked for, in part for a range (the inner chunks of a shard).
 *
 * @author Luc Girardin
 */
class BlobZarrStore(private val files: Map<String, JsAny>, override val description: String) : ZarrStore {
    override suspend fun get(key: String): ByteArray? = files[key]?.let { BlobSource(it).readAll() }

    override suspend fun getRange(key: String, offset: Long, length: Int): ByteArray? {
        val blob = files[key] ?: return null
        val size = blobSize(blob).toLong()
        val start = offset.coerceIn(0, size)
        return readBlob(blob, start, minOf(size, start + length))
    }

    override suspend fun getSuffix(key: String, length: Int): ByteArray? {
        val blob = files[key] ?: return null
        val size = blobSize(blob).toLong()
        return readBlob(blob, maxOf(0, size - length), size)
    }

    override suspend fun list(prefix: String): List<String> =
        files.keys.filter { it.startsWith(prefix) && it.length > prefix.length }.map { it.substring(prefix.length).substringBefore('/') }.distinct()
}
