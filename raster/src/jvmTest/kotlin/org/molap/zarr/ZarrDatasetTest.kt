/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.zarr

import org.molap.array.ArraySlice
import org.molap.array.parseCfTime
import org.molap.io.FileSource
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * The xarray dataset of generate.py (climate_v2.zarr, climate_v3.zarr, climate_v3.zip): t2m(time, lat, lon) packed as
 * int16 with scale_factor 0.01, add_offset 10 and _FillValue -32768, equal to 10 + 0.5 t - 0.25 y + 0.1 x but missing
 * at (0, 0, 0); tp = 0.01 (1000 t + 100 y + x) in float32; time every 6 hours from 2024-01-01 in "hours since".
 */
class ZarrDatasetTest {
    private fun resource(name: String) = File(javaClass.getResource("/zarr/$name")!!.toURI())

    private fun stores(): List<ZarrStore> = listOf(
        FileZarrStore(resource("climate_v2.zarr").toPath()),
        FileZarrStore(resource("climate_v3.zarr").toPath()),
        runBlocking { ZipZarrStore.open(FileSource(resource("climate_v3.zip").toPath())) },
    )

    private fun t2m(t: Int, y: Int, x: Int) = 10.0 + 0.5 * t - 0.25 * y + 0.1 * x

    @Test
    fun conventions() = runBlocking {
        for (store in stores()) {
            val dataset = ZarrDataset.open(store)
            assertEquals(mapOf("time" to 6, "lat" to 11, "lon" to 21), dataset.dimensions, store.description)
            assertEquals(setOf("time", "lat", "lon"), dataset.coordinates.keys)
            assertEquals(listOf("t2m", "tp"), dataset.dataVariables.map { it.name }.sorted())
            assertEquals("Synthetic Swiss temperature", dataset.title)
            val t2m = dataset["t2m"]!!
            assertEquals("t2m: 2 metre temperature (degC)", t2m.label)
            val values = t2m.read()
            assertTrue(values[0].isNaN(), "The _FillValue as NaN in ${store.description}")
            for (t in 0 until 6) for (y in 0 until 11) for (x in 0 until 21) {
                if (t + y + x == 0) continue
                val v = values[(t * 11 + y) * 21 + x]
                assertTrue(abs(v - t2m(t, y, x)) < 0.006, "t2m[$t, $y, $x] = $v, ${t2m(t, y, x)} expected in ${store.description}")
            }
            val time = dataset["time"]!!
            assertTrue(time.isTime)
            val times = time.readTimes()
            assertEquals(Instant.parse("2024-01-01T00:00:00Z"), times[0])
            assertEquals(Instant.parse("2024-01-02T06:00:00Z"), times[5])
            assertEquals(48.0, dataset["lat"]!!.read()[0])
            assertEquals(10.75, dataset["lon"]!!.read()[20])
        }
    }

    @Test
    fun dataFrame() = runBlocking {
        for (store in stores()) {
            val dataset = ZarrDataset.open(store)
            assertEquals(listOf("t2m", "tp"), dataset.defaultVariables())
            val frame = dataset.toDataFrame()
            assertEquals(6 * 11 * 21, frame.rowCount)
            assertEquals(listOf("time", "lat", "lon", "t2m", "tp"), frame.columns().toList())
            assertEquals(Instant::class, frame.getColumnClass("time"))
            assertNull(frame.getValueAt(0, "t2m"), "The missing temperature as null")
            // Row of (t, y, x) = (2, 3, 4)
            val row = (2 * 11 + 3) * 21 + 4
            assertEquals(Instant.parse("2024-01-01T12:00:00Z"), frame.getValueAt(row, "time"))
            assertEquals(47.25, frame.getValueAt(row, "lat"))
            assertEquals(6.75, frame.getValueAt(row, "lon"))
            assertTrue(abs((frame.getValueAt(row, "t2m") as Double) - t2m(2, 3, 4)) < 0.006)
            assertTrue(abs((frame.getValueAt(row, "tp") as Double) - 0.01 * 2304) < 1e-4)

            // One time, every other latitude, a variable alone
            val slice = dataset.toDataFrame(listOf("tp"), mapOf("time" to ArraySlice.index(5), "lat" to ArraySlice(0, 11, 2)))
            assertEquals(1 * 6 * 21, slice.rowCount)
            assertEquals(listOf("time", "lat", "lon", "tp"), slice.columns().toList())
            assertEquals(Instant.parse("2024-01-02T06:00:00Z"), slice.getValueAt(0, "time"))
            assertEquals(47.5, slice.getValueAt(21, "lat"))
            assertTrue(abs((slice.getValueAt(21 + 3, "tp") as Double) - 0.01 * 5203) < 1e-4)
            assertEquals(126L, dataset.rowCount(listOf("tp"), mapOf("time" to ArraySlice.index(5), "lat" to ArraySlice(0, 11, 2))))
        }
    }

    private fun time(units: String, calendar: String?, value: Double): Instant =
        Instant.fromEpochMilliseconds(parseCfTime(units, calendar)!!.epochMillis(value))

    @Test
    fun cfTimes() {
        assertEquals(Instant.parse("2024-01-01T05:00:00Z"), time("hours since 2024-01-01", null, 5.0))
        assertEquals(Instant.parse("1970-01-03T00:00:00Z"), time("days since 1970-01-01 00:00:00", "standard", 2.0))
        assertEquals(Instant.parse("1900-01-01T00:00:10Z"), time("seconds since 1900-01-01T00:00:00Z", "gregorian", 10.0))
        assertEquals(Instant.parse("1970-01-01T01:30:00Z"), time("minutes since 1970-01-01 02:00:00 +01:00", null, 30.0))
        assertNull(parseCfTime("degC", null))
        assertNull(parseCfTime("days since 2000-01-01", "none"))
    }

    /**
     * The calendars of climate models (CMIP6): their dates as those of the same year, month and day, as xarray and
     * cftime show them.
     */
    @Test
    fun modelCalendars() {
        // CESM2 (Pangeo CMIP6): 1849 years of 365 days since year 1, then the middle of January 1850
        assertEquals(Instant.parse("1850-01-01T00:00:00Z"), time("days since 0001-01-01 00:00:00", "noleap", 674_885.0))
        assertEquals(Instant.parse("1850-01-16T12:00:00Z"), time("days since 0001-01-01 00:00:00", "noleap", 674_900.5))
        // No 29 February: from 28 February to 1 March in a day, a leap year too
        assertEquals(Instant.parse("2000-03-01T00:00:00Z"), time("days since 2000-02-28", "365_day", 1.0))
        assertEquals(Instant.parse("2001-02-28T00:00:00Z"), time("days since 2000-02-28", "noleap", 365.0))
        // 29 February every year
        assertEquals(Instant.parse("2001-03-01T00:00:00Z"), time("days since 2001-02-28", "all_leap", 2.0))
        // Months of 30 days: 30 February as the last day of February
        assertEquals(Instant.parse("1850-02-16T00:00:00Z"), time("days since 1850-01-01", "360_day", 45.0))
        assertEquals(Instant.parse("1850-02-28T00:00:00Z"), time("days since 1850-01-01", "360_day", 59.0))
        assertEquals(Instant.parse("1851-01-01T00:00:00Z"), time("days since 1850-01-01", "360_day", 360.0))
        assertEquals(Instant.parse("1850-07-01T06:00:00Z"), time("hours since 1850-01-01", "360_day", 180.0 * 24 + 6))
        // The Julian calendar counts real days: its 1 January 1900 is the 13th of the Gregorian one, and its 2 March
        // (after its 29 February 1900) the 15th
        assertEquals(Instant.parse("1900-01-13T00:00:00Z"), time("days since 1900-01-01", "julian", 0.0))
        assertEquals(Instant.parse("1900-03-15T00:00:00Z"), time("days since 1900-01-01", "julian", 61.0))
    }

    /** The longitudes of 0..360 of the data frames from -180 to 180, where the maps place them. */
    @Test
    fun longitudes() = runBlocking {
        val dataset = ZarrDataset.open(FileZarrStore(resource("global_v2.zarr").toPath()))
        val variable = dataset.dataVariables.first().name
        val slices = mapOf("time" to ArraySlice.index(0))
        val shifted = dataset.toDataFrame(listOf(variable), slices)
        val raw = dataset.toDataFrame(listOf(variable), slices, longitudesFrom180 = false)
        val longitudes = (0 until shifted.rowCount).map { shifted.getValueAt(it, "longitude") as Double }
        val original = (0 until raw.rowCount).map { raw.getValueAt(it, "longitude") as Double }
        assertTrue(original.max() > 180.0, "0..360 in the store: ${original.max()}")
        assertTrue(longitudes.all { it >= -180.0 && it < 180.0 }, "${longitudes.min()}..${longitudes.max()}")
        assertEquals(original.map { if (it >= 180.0) it - 360.0 else it }, longitudes)
    }
}
