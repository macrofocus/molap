/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zarr

import org.molap.array.ArrayLocations
import org.molap.array.ArraySelection

/** The names of the metadata documents of a Zarr hierarchy at the root of its store (Zarr 3, then 2). */
internal val ZARR_METADATA = listOf("zarr.json", ".zgroup", ".zarray", ".zmetadata")

/**
 * Where Zarr datasets are: a folder ("data.zarr", or any folder of a Zarr hierarchy), a zip ("data.zarr.zip"), a web
 * server (http(s) addresses with ".zarr" in their path, s3:// and gs:// buckets, or any address after "zarr:"), and in
 * a browser with Wasm the folders and zips the user picked or dropped on the page. A group of the store can follow the store
 * ("data.zarr/era5"), and the selection a "#" ([ArraySelection]). [ArrayLocations] reads them, as the other formats.
 *
 * @author Luc Girardin
 */
object ZarrLocations {
    /** Before any address: a Zarr store, whatever its name. */
    const val PREFIX = "zarr:"

    /** Where a location's store, group and selection are. */
    class Parts(val store: String, val group: String, val fragment: String?)

    private val STORE_END = Regex("""\.zarr(\.zip)?(?=[/\\]|$)""", RegexOption.IGNORE_CASE)

    /** Whether [location] is one of a Zarr dataset: by its name or its scheme, or a folder holding a hierarchy. */
    fun isZarr(location: String): Boolean {
        if (location.startsWith(PREFIX) || location.startsWith("s3://") || location.startsWith("gs://")) return true
        val path = location.substringBefore('#').substringBefore('?').trimEnd('/', '\\')
        if (Regex("""\.zarr(\.zip)?([/\\]|$)""", RegexOption.IGNORE_CASE).containsMatchIn(path)) return true
        if (location.contains("://")) return false
        return isZarrFolder(path)
    }

    /** The store, group and fragment of [location]: the store ends at its ".zarr" (or ".zarr.zip"), the group follows. */
    fun parts(location: String): Parts {
        val fragment = location.substringAfter('#', "").takeIf { '#' in location }
        val full = location.removePrefix(PREFIX).substringBefore('#').trimEnd('/', '\\')
        val match = STORE_END.find(full)
        return if (match != null) {
            Parts(full.substring(0, match.range.last + 1), full.substring(match.range.last + 1).trim('/', '\\').replace('\\', '/'), fragment)
        } else {
            Parts(full, "", fragment)
        }
    }

    /** The name of a document opened from [location]: its folder or file without ".zarr", then its group. */
    fun name(location: String): String {
        val parts = parts(location)
        val base = parts.store.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("""\.zarr(\.zip)?$""", RegexOption.IGNORE_CASE), "").ifEmpty { parts.store }
        return listOf(base, parts.group.substringAfterLast('/')).filter { it.isNotEmpty() }.joinToString(" – ")
    }

    /** The datasets of [root]: each group with arrays (the root first), by path. */
    fun datasets(root: ZarrNode): Map<String, ZarrDataset> {
        val result = LinkedHashMap<String, ZarrDataset>()
        fun visit(node: ZarrNode) {
            when (node) {
                is ZarrGroup -> {
                    if (node.arrays.isNotEmpty()) result[node.path] = ZarrDataset.of(node)
                    node.groups.sortedBy { it.name }.forEach { visit(it) }
                }
                else -> result[node.path] = ZarrDataset.of(node)
            }
        }
        visit(root)
        return result
    }

    /** The datasets of the store at [store] (the [Parts.store] of a location) by path ([datasets]); at least one. */
    suspend fun openDatasets(store: String): Map<String, ZarrDataset> {
        val opened = openZarrStore(store)
        try {
            val datasets = datasets(Zarr.open(opened))
            require(datasets.isNotEmpty()) { "No arrays in $store" }
            return datasets
        } catch (e: Throwable) {
            opened.close()
            throw e
        }
    }
}

/** Whether [path] is a folder holding a Zarr hierarchy (on the JVM; the other platforms have no folders to look at). */
internal expect fun isZarrFolder(path: String): Boolean

/**
 * The Zarr store at [location] (the store of a [ZarrLocations.Parts]), as the platform reads it: a folder, a zip or a
 * web server on the JVM; a web server, a zip on one, or, with Wasm, the folders and zips picked or dropped in a browser;
 * a web server on iOS.
 */
internal expect suspend fun openZarrStore(location: String): ZarrStore
