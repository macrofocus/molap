/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.array

import org.molap.geotiff.GeoTiffDataset
import org.molap.io.RandomAccessSource
import org.molap.zarr.ZarrLocations

/**
 * Datasets of N-dimensional arrays wherever a data file is, whatever their format: Zarr ([ZarrLocations]: folders, zips,
 * web servers and buckets), GeoTIFF and Cloud Optimized GeoTIFF (".tif" and ".tiff" files, on a web server read by
 * ranges, and in a browser with Wasm those the user picked or dropped, read in place: `BrowserPickedFiles`), NetCDF 3 and NetCDF 4 (".nc", ".nc4" and
 * ".netcdf" files, on the JVM: a file, or an address read by ranges). Opened by [openDatasets]: rasters are made of them
 * (`Raster.of`), or data frames, a row per element of the grid ([ArrayDataset.toDataFrame]).
 *
 * What to read of them, the selection, follows a "#" ([ArraySelection]).
 *
 * @author Luc Girardin
 */
object ArrayLocations {
    private val GEOTIFF = Regex("""\.(tiff?)$""", RegexOption.IGNORE_CASE)
    private val NETCDF = Regex("""\.(nc|nc4|netcdf)$""", RegexOption.IGNORE_CASE)

    /** The extensions of the files of arrays an Open dialog offers (the Zarr zips are among the zips). */
    val extensions: List<String> = listOf("tif", "tiff", "nc", "nc4", "netcdf")

    /** The location without its selection (after a "#"). */
    private fun withoutFragment(location: String): String = location.substringBefore('#')

    /** Whether [location] is a GeoTIFF: a file or address (or a file picked in a browser) named ".tif" or ".tiff". */
    fun isGeoTiff(location: String): Boolean = GEOTIFF.containsMatchIn(withoutFragment(location).substringBefore('?').trimEnd('/'))

    /** Whether [location] is a NetCDF file: a file or address named ".nc", ".nc4" or ".netcdf". */
    fun isNetcdf(location: String): Boolean = NETCDF.containsMatchIn(withoutFragment(location).substringBefore('?').trimEnd('/'))

    /** Whether [location] holds arrays this reads: a GeoTIFF, a NetCDF file or a Zarr dataset. */
    fun isArray(location: String): Boolean = isGeoTiff(location) || isNetcdf(location) || ZarrLocations.isZarr(location)

    /** The selection of [location] (after its "#"), null without one. */
    fun fragment(location: String): String? = location.substringAfter('#', "").takeIf { '#' in location }

    /** The group of [location] its datasets are looked for in first: that after a Zarr store, none for the other formats. */
    fun group(location: String): String = if (isGeoTiff(location) || isNetcdf(location)) "" else ZarrLocations.parts(location).group

    /** The name of a document opened from [location]: its file without its extension, or as [ZarrLocations.name]. */
    fun name(location: String): String = if (isGeoTiff(location) || isNetcdf(location)) {
        withoutFragment(location).substringBefore('?').trimEnd('/').substringAfterLast('/').substringAfterLast('\\').replace(GEOTIFF, "").replace(NETCDF, "")
    } else {
        ZarrLocations.name(location)
    }

    /**
     * The datasets at [location] by path (at least one): the groups of a Zarr store with arrays, the GeoTIFF, the groups
     * of a NetCDF file ("" its root).
     */
    suspend fun openDatasets(location: String): Map<String, ArrayDataset> {
        if (isNetcdf(location)) return openNetcdf(withoutFragment(location))
        if (isGeoTiff(location)) {
            val path = withoutFragment(location)
            val file = path.substringBefore('?').trimEnd('/').substringAfterLast('/').substringAfterLast('\\')
            return mapOf("" to GeoTiffDataset.open(openGeoTiffSource(path), file))
        }
        return ZarrLocations.openDatasets(ZarrLocations.parts(location).store)
    }
}

/**
 * The bytes of the GeoTIFF at [location], as the platform reads them: a file, or an address read by ranges (s3:// and
 * gs:// through their HTTPS endpoints) on the JVM; an address read by ranges (which must allow the origin of the page),
 * or, with Wasm, a file the user picked or dropped, in a browser; an address read whole on iOS.
 */
internal expect suspend fun openGeoTiffSource(location: String): RandomAccessSource

/**
 * The groups of the NetCDF file at [location] by their full names ("" the root): a file, or an address read by ranges
 * (s3:// and gs:// through their HTTPS endpoints), on the JVM (NetCDF-Java); refused elsewhere, where there is no
 * reader of NetCDF 4 (HDF5).
 */
internal expect suspend fun openNetcdf(location: String): Map<String, ArrayDataset>
