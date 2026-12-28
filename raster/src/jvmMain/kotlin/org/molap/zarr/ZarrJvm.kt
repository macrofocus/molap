/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zarr

import org.molap.io.FileSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.name

/**
 * A Zarr hierarchy in a folder ("data.zarr"): each key a file under it.
 *
 * @author Luc Girardin
 */
class FileZarrStore(val root: Path) : ZarrStore {
    override val description: String get() = root.toString()

    private fun file(key: String): Path = key.split('/').fold(root) { path, part -> path.resolve(part) }

    override suspend fun get(key: String): ByteArray? = withContext(Dispatchers.IO) {
        val file = file(key)
        if (Files.isRegularFile(file)) Files.readAllBytes(file) else null
    }

    override suspend fun getRange(key: String, offset: Long, length: Int): ByteArray? = withContext(Dispatchers.IO) {
        withSource(file(key)) { it.readNow(offset, minOf(length.toLong(), it.size - offset).toInt()) }
    }

    override suspend fun getSuffix(key: String, length: Int): ByteArray? = withContext(Dispatchers.IO) {
        withSource(file(key)) { val n = minOf(length.toLong(), it.size); it.readNow(it.size - n, n.toInt()) }
    }

    /** A file kept open, closed when evicted once no read uses it any more. */
    private class OpenFile(val source: FileSource) {
        var users = 0
        var evicted = false
    }

    /**
     * The shards read by ranges, kept open (in the order of their use): a file was opened for each inner chunk, and
     * for the index of its shard.
     */
    private val open = LinkedHashMap<Path, OpenFile>(16, 0.75f, true)

    private var closed = false

    /** [read] of the file, opened once for the reads that follow; null when it is not a file. */
    private fun <T> withSource(file: Path, read: (FileSource) -> T): T? {
        val entry = synchronized(open) {
            val entry = open[file] ?: run {
                if (closed || !Files.isRegularFile(file)) return null
                OpenFile(FileSource(file)).also { open[file] = it }
            }
            entry.users++
            while (open.size > MAX_OPEN_FILES) {
                val eldest = open.entries.first()
                open.remove(eldest.key)
                eldest.value.evicted = true
                if (eldest.value.users == 0) eldest.value.source.close()
            }
            entry
        }
        try {
            return read(entry.source)
        } finally {
            synchronized(open) {
                entry.users--
                if (entry.evicted && entry.users == 0) entry.source.close()
            }
        }
    }

    override fun close() {
        synchronized(open) {
            closed = true
            for (entry in open.values) {
                entry.evicted = true
                if (entry.users == 0) entry.source.close()
            }
            open.clear()
        }
    }

    override suspend fun list(prefix: String): List<String> = withContext(Dispatchers.IO) {
        val folder = if (prefix.isEmpty()) root else file(prefix.trimEnd('/'))
        if (!folder.isDirectory()) emptyList() else Files.list(folder).use { stream -> stream.map { it.name }.toList().sorted() }
    }
}

/** The shard files a [FileZarrStore] keeps open. */
private const val MAX_OPEN_FILES = 32

/**
 * The store of [location]: a folder ("data.zarr"), a zip file ("data.zarr.zip"), or an http(s)://, s3:// or gs://
 * address (a folder on a web server, or a zip there when it ends with ".zip").
 */
suspend fun ZarrStore.Companion.open(location: String): ZarrStore {
    if (location.startsWith("http://") || location.startsWith("https://") || location.startsWith("s3://") || location.startsWith("gs://")) {
        return HttpZarrStore(location)
    }
    val path = Path.of(location)
    return if (Files.isDirectory(path)) FileZarrStore(path) else ZipZarrStore.open(FileSource(path), path.toString())
}
