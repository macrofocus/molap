/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.array

import org.molap.zarr.ZarrLocations
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The locations of datasets of arrays and the selections after them, by their text alone: on every platform. */
class LocationsTest {
    @Test
    fun locations() {
        assertTrue(ArrayLocations.isGeoTiff("/data/lv95.tif"))
        assertTrue(ArrayLocations.isGeoTiff("https://example.com/dem.TIFF?x=1#vars=dem"))
        assertTrue(ArrayLocations.isArray("/data/lv95.tif"))
        assertTrue(ArrayLocations.isArray("s3://bucket/era5.zarr"))
        assertFalse(ArrayLocations.isArray("https://example.com/data.csv"))
        assertEquals("lv95", ArrayLocations.name("/data/lv95.tif#vars=lv95"))
        assertEquals("era5", ArrayLocations.name("https://example.com/era5.zarr"))
    }

    @Test
    fun netcdf() {
        assertTrue(ArrayLocations.isNetcdf("climate_nc4.nc") && ArrayLocations.isArray("climate_nc4.nc"))
        assertTrue(ArrayLocations.isNetcdf("https://example.com/era5.NC4?x=1") && ArrayLocations.isNetcdf("data.netcdf#vars=t2m"))
        assertFalse(ArrayLocations.isNetcdf("data.ncx"))
        assertEquals("climate_nc4", ArrayLocations.name("climate_nc4.nc#vars=t2m"))
        assertTrue("nc" in ArrayLocations.extensions)
    }

    @Test
    fun recognized() {
        assertTrue(ZarrLocations.isZarr("/data/era5.zarr.zip"))
        assertTrue(ZarrLocations.isZarr("https://example.com/data/era5.zarr/surface#vars=t2m"))
        assertTrue(ZarrLocations.isZarr("s3://bucket/path/dataset"))
        assertTrue(ZarrLocations.isZarr("zarr:https://example.com/dataset"))
        assertFalse(ZarrLocations.isZarr("https://example.com/data.csv"))
    }

    @Test
    fun parts() {
        val parts = ZarrLocations.parts("https://example.com/data/era5.zarr/surface/hourly#vars=t2m;time=0:24")
        assertEquals("https://example.com/data/era5.zarr", parts.store)
        assertEquals("surface/hourly", parts.group)
        assertEquals("vars=t2m;time=0:24", parts.fragment)
        assertEquals("era5 – hourly", ZarrLocations.name("https://example.com/data/era5.zarr/surface/hourly"))
        assertEquals("climate_v3", ZarrLocations.name("/x/climate_v3.zarr"))
        assertEquals("s3://bucket/path", ZarrLocations.parts("s3://bucket/path/").store)
    }

    @Test
    fun selections() {
        val selection = ArraySelection.parse("vars=lv95;spread=band;y=0:30:2")!!
        assertEquals(listOf("band"), selection.spread)
        assertEquals(mapOf("y" to ArraySlice(0, 30, 2)), selection.slices)
        assertEquals(selection, ArraySelection.parse(selection.fragment()))
        assertEquals("vars=t2m;time=3", ArraySelection("", listOf("t2m"), mapOf("time" to ArraySlice.index(3))).fragment())
    }

    @Test
    fun fragments() {
        val selection = ArraySelection.parse("group=era5;vars=t2m,tp;time=0:24;lat=0:721:4;level=3")!!
        assertEquals("era5", selection.group)
        assertEquals(listOf("t2m", "tp"), selection.variables)
        assertEquals(mapOf("time" to ArraySlice(0, 24), "lat" to ArraySlice(0, 721, 4), "level" to ArraySlice.index(3)), selection.slices)
        assertEquals("group=era5;vars=t2m,tp;time=0:24;lat=0:721:4;level=3", selection.fragment())
        assertNull(ArraySelection.parse("time=0:3"), "No variables")
        // Escaped as in a URL
        assertEquals(listOf("2m temperature", "té"), ArraySelection.parse("vars=2m%20temperature,t%C3%A9")!!.variables)
        assertEquals(listOf("a+b", "100%"), ArraySelection.parse("vars=a%2Bb,100%")!!.variables)
    }
}
