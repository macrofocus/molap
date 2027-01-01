/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.array

import kotlinx.coroutines.runBlocking
import org.molap.zarr.FileZarrStore
import org.molap.zarr.ZarrDataset
import org.molap.zarr.ZarrLocations
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The datasets opened at their locations: a GeoTIFF, a NetCDF file and its groups, a Zarr store in a folder and in a zip. */
class ArrayLocationsTest {
    private fun resource(name: String) = File(javaClass.getResource("/$name")!!.toURI())

    @Test
    fun opened() = runBlocking {
        val locations = mapOf(
            "geotiff/lv95.tif" to setOf(""), "netcdf/groups.nc" to setOf("", "era5"),
            "zarr/climate_v3.zarr" to setOf(""), "zarr/climate_v3.zip" to setOf(""),
        )
        for ((name, groups) in locations) {
            val datasets = ArrayLocations.openDatasets(resource(name).path + "#vars=t2m")
            assertEquals(groups, datasets.keys, name)
            closeAll(datasets.values)
        }
    }

    @Test
    fun zarrFolders() {
        assertTrue(ZarrLocations.isZarr(resource("zarr/climate_v3.zarr").path))
        assertFalse(ZarrLocations.isZarr(resource("zarr/climate_v3.zip").path), "A zip without .zarr in its name")
        assertFalse(ZarrLocations.isZarr(resource("zarr").path), "A folder of stores is not one")
        // Recognized by its metadata, whatever its name
        val folder = kotlin.io.path.createTempDirectory("climate").toFile()
        try {
            assertFalse(ZarrLocations.isZarr(folder.path))
            resource("zarr/climate_v3.zarr/zarr.json").copyTo(File(folder, "zarr.json"))
            assertTrue(ZarrLocations.isZarr(folder.path))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun defaults() {
        val dataset = runBlocking { ZarrDataset.open(FileZarrStore(resource("zarr/climate_v3.zarr").toPath())) }
        val variables = listOf("t2m", "tp")
        assertEquals(emptyMap(), ArraySelection.defaultSlices(dataset, variables, 2000))
        // The time at its first index: 11 x 21 rows
        assertEquals(mapOf("time" to ArraySlice.index(0)), ArraySelection.defaultSlices(dataset, variables, 300))
        // Then every third latitude and longitude: 4 x 7 rows
        val small = ArraySelection.defaultSlices(dataset, variables, 50)
        assertEquals(mapOf("time" to ArraySlice.index(0), "lat" to ArraySlice(0, 11, 3), "lon" to ArraySlice(0, 21, 3)), small)
        assertEquals(28L, dataset.rowCount(variables, small))
    }
}
