/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.zarr

import org.molap.io.BlobSource
import org.molap.io.BrowserDataAccess
import org.molap.io.BrowserHttpSource
import org.molap.io.CachedSource

/** A browser has no folders to look at: the folders of the user are picked or dropped ([BrowserZarrStores]). */
internal actual fun isZarrFolder(path: String): Boolean = false

/**
 * A folder or a zip of the user's ([BrowserZarrStores]); a zip on a web server, read by ranges; any other address as
 * a web server of the keys of the store (s3:// and gs:// through their HTTPS endpoints), which must allow the origin
 * of the page (CORS).
 */
internal actual suspend fun openZarrStore(location: String): ZarrStore {
    BrowserZarrStores.store(location)?.let { return it }
    val url = HttpZarrStore.httpUrlOf(location)
    return if (url.substringBefore('?').endsWith(".zip", ignoreCase = true)) {
        ZipZarrStore.open(CachedSource(BrowserHttpSource.open(url, BrowserDataAccess.headers(url), BrowserDataAccess.credentials(url))), url)
    } else {
        // The headers granted to its server ([BrowserDataAccess]); its cookies are not sent (molap's httpGet has no credentials)
        HttpZarrStore(url, BrowserDataAccess.headers(url))
    }
}

/**
 * The Zarr stores of the user's files that a browser page reads in place, without uploading or reading them whole: the
 * folders and the zips (data.zarr.zip) picked or dropped on the page. Each is kept for the life of the page under a location of its own ("zarr:picked:1/era5.zarr"), opened, and
 * reloaded, as the stores on the web are.
 *
 * @author Luc Girardin
 */
object BrowserZarrStores {
    private const val SCHEME = "picked:"
    private val opened = HashMap<String, ZarrStore>()
    private val openers = HashMap<String, suspend () -> ZarrStore>()
    private var count = 0

    /** The location of a store named [name] (the folder or the file) that [open] opens when first read. */
    private fun add(name: String, open: suspend () -> ZarrStore): String {
        // A "#" would start the selection of the location
        val store = "$SCHEME${++count}/" + name.replace('#', '_')
        openers[store] = open
        return ZarrLocations.PREFIX + store
    }

    /**
     * The location of the folder [name] whose files are [files], by their path in it ("t2m/.zarray"); when the
     * hierarchy is in one of its subfolders (the folder above "era5.zarr" picked), that subfolder.
     */
    fun addFolder(name: String, files: Map<String, JsAny>): String {
        val root = if (files.keys.any { it in ZARR_METADATA }) "" else {
            files.keys.filter { it.substringAfterLast('/') in ZARR_METADATA }.minByOrNull { it.count { c -> c == '/' } }
                ?.substringBeforeLast('/', "")?.let { if (it.isEmpty()) "" else "$it/" } ?: ""
        }
        val inRoot = if (root.isEmpty()) files else files.filterKeys { it.startsWith(root) }.mapKeys { it.key.removePrefix(root) }
        val shown = if (root.isEmpty()) name else root.trimEnd('/').substringAfterLast('/')
        return add(shown) { BlobZarrStore(inRoot, shown) }
    }

    /** The location of the folder [name] whose files are [files] (an array of Files of the browser) at [paths] in it (an array of strings). */
    fun addFolder(name: String, paths: JsAny, files: JsAny): String {
        val byPath = LinkedHashMap<String, JsAny>()
        for (i in 0 until jsLength(paths)) byPath[jsStringAt(paths, i).toString()] = jsItemAt(files, i)
        return addFolder(name, byPath)
    }

    /** The location of the zip [name] (a File of the browser). */
    fun addZip(name: String, file: JsAny): String = add(name) { ZipZarrStore.open(BlobSource(file), name) }

    /** The store of a location given by [addFolder] or [addZip] (its [ZarrLocations.Parts.store]), else null. */
    internal suspend fun store(location: String): ZarrStore? {
        if (!location.startsWith(SCHEME)) return null
        opened[location]?.let { return it }
        val open = openers[location] ?: throw IllegalStateException("$location is no longer available: open it again")
        return open().also { opened[location] = it }
    }
}

private fun jsLength(array: JsAny): Int = js("array.length")

private fun jsStringAt(array: JsAny, index: Int): JsString = js("array[index]")

private fun jsItemAt(array: JsAny, index: Int): JsAny = js("array[index]")
