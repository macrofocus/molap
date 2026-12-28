/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import org.molap.zarr.FileZarrStore
import org.molap.zarr.ZarrDataset
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Rasters derived from others: computed cell by cell when read, from the variables of molap-raster's
 * test stores, compared with the same computation on their slices read directly; an input fixed at one time, the same
 * at every time of the result; the global store (arrays of time, longitude, latitude over 0..360) as it is shown; read
 * by windows and blocks; what is refused. Inputs on other grids: ResampleTest.
 */
class CombineTest {
    private fun dataset(path: String) = runBlocking { ZarrDataset.open(FileZarrStore(File(javaClass.getResource(path)!!.toURI()).toPath())) }

    private fun raster(path: String, variable: String) = runBlocking { dataset(path).let { Raster.of(it, it[variable]!!)!! } }

    private fun same(got: Float, want: Double, what: String) =
        assertTrue(if (want.isNaN()) got.isNaN() else abs(got - want) <= 1e-5 * maxOf(1.0, abs(want)), "$what: $got, expected $want")

    @AfterTest
    fun reset() {
        overValues = 8_000_000L
    }

    @Test
    fun anExpressionOfTwoVariables() = runBlocking {
        val t2m = raster("/zarr/climate_v3.zarr", "t2m")
        val tp = raster("/zarr/climate_v3.zarr", "tp")
        val derived = combine(mapOf("t2m" to RasterInput(t2m), "tp" to RasterInput(tp)), "(t2m - tp) / (t2m + tp)", "ratio", mapOf("units" to "1"))
        assertEquals("ratio", derived.variable.name)
        assertEquals("(t2m - tp) / (t2m + tp)", derived.variable.longName)
        assertEquals(listOf("time"), derived.others)
        assertEquals(6, derived.size("time"))
        assertEquals(t2m.width to t2m.height, derived.width to derived.height)
        for (time in 0 until 6) {
            val a = t2m.slice(mapOf("time" to time))
            val b = tp.slice(mapOf("time" to time))
            val c = derived.slice(mapOf("time" to time))
            for (i in a.values.indices) {
                val x = a.values[i].toDouble()
                val y = b.values[i].toDouble()
                same(c.values[i], (x - y) / (x + y), "time $time, cell $i")
            }
        }
        // The cell without a temperature (the first at the first time) has none
        assertTrue(derived.slice(mapOf("time" to 0)).values[0].isNaN())
        // The time of the result is that of its inputs
        assertEquals(t2m.dataset.coordinates["time"], derived.dataset.coordinates["time"])
    }

    /** An input at one time: the change of the temperature since the first time, at every time. */
    @Test
    fun anInputAtOneTime() = runBlocking {
        val t2m = raster("/zarr/climate_v3.zarr", "t2m")
        val change = combine(listOf(RasterInput(t2m), RasterInput(t2m, mapOf("time" to 1))), "change") { (now, first) -> now - first }
        assertEquals(listOf("time"), change.others)
        for (time in listOf(0, 3, 5)) {
            val now = t2m.slice(mapOf("time" to time)).values
            val first = t2m.slice(mapOf("time" to 1)).values
            val got = change.slice(mapOf("time" to time)).values
            for (i in now.indices) same(got[i], now[i].toDouble() - first[i], "time $time, cell $i")
        }
        // Both fixed: no time left
        val difference = combine(listOf(RasterInput(t2m, mapOf("time" to 5)), RasterInput(t2m, mapOf("time" to 0))), "difference") { (a, b) -> a - b }
        assertEquals(emptyList(), difference.others)
        // 0.5 a step: 2.5 apart (the cells read as the floats of the slices)
        assertTrue(difference.slice().values.drop(1).all { abs(it - 2.5f) < 1e-4f })
    }

    /**
     * The global store: its arrays of (time, longitude, latitude), its longitudes of 0..360 shown from -180, the result
     * the same as its slices; read by windows (the blocks of an aggregation, a window at a time) as whole.
     */
    @Test
    fun theGlobalStoreAsShown() = runBlocking {
        val value = raster("/zarr/global_v2.zarr", "value")
        val doubled = combine(mapOf("value" to RasterInput(value)), "value * 2 + 1", "doubled")
        for (time in 0 until 2) {
            val a = value.slice(mapOf("time" to time))
            val b = doubled.slice(mapOf("time" to time))
            assertEquals(a.width to a.height, b.width to b.height)
            for (i in a.values.indices) same(b.values[i], a.values[i] * 2.0 + 1, "time $time, cell $i")
        }
        for (i in 0 until 4) assertEquals(value.bounds[i], doubled.bounds[i], 1e-9)
        val whole = doubled.slice(mapOf("time" to 1))
        for (limit in listOf(8_000_000L, 50L)) {
            overValues = limit
            val blocks = doubled.aggregate(mapOf("time" to 1), 3)
            for (r in 0 until blocks.height) for (c in 0 until blocks.width) {
                var sum = 0.0
                var count = 0
                for (y in r * 3 until minOf(whole.height, (r + 1) * 3)) for (x in c * 3 until minOf(whole.width, (c + 1) * 3)) {
                    sum += whole[y, x]; count++
                }
                same(blocks[r, c], sum / count, "limit $limit, block $r, $c")
            }
        }
        // Its values at points, as those of its slice
        val at = doubled.valuesAt(doubleArrayOf(10.0, -120.0), doubleArrayOf(45.0, -30.0), mapOf("time" to 1))
        same(at[0].toFloat(), whole.valueAt(45.0, 10.0), "At 45 N 10 E")
        same(at[1].toFloat(), whole.valueAt(-30.0, -120.0), "At 30 S 120 W")
    }

    /** NULL is no value; a test is 1 or 0. */
    @Test
    fun nullsAndTests() = runBlocking {
        val t2m = raster("/zarr/climate_v3.zarr", "t2m")
        val warm = combine(mapOf("t" to RasterInput(t2m)), "IF t > 11 THEN t ELSE NULL", "warm")
        val test = combine(mapOf("t" to RasterInput(t2m)), "t > 11", "test")
        val a = t2m.slice(mapOf("time" to 2)).values
        val w = warm.slice(mapOf("time" to 2)).values
        val b = test.slice(mapOf("time" to 2)).values
        for (i in a.indices) {
            if (a[i].isNaN()) continue
            if (a[i] > 11) same(w[i], a[i].toDouble(), "warm $i") else assertTrue(w[i].isNaN(), "Not warm $i: ${w[i]}")
            assertEquals(if (a[i] > 11) 1f else 0f, b[i], "test $i")
        }
    }

    /** The other ways to give no value, and what is computed with it. */
    @Test
    fun nullsWithin() = runBlocking {
        val t2m = raster("/zarr/climate_v3.zarr", "t2m")
        val a = t2m.slice(mapOf("time" to 2)).values
        for ((expression, whole) in listOf("CASE WHEN t > 11 THEN t END" to 1.0, "(IF t > 11 THEN t ELSE NULL) * 2" to 2.0, "NULLIF(IF t > 11 THEN t ELSE 0, 0)" to 1.0)) {
            val values = combine(mapOf("t" to RasterInput(t2m)), expression, "x").slice(mapOf("time" to 2)).values
            for (i in a.indices) if (!a[i].isNaN()) {
                if (a[i] > 11) same(values[i], a[i] * whole, "$expression $i") else assertTrue(values[i].isNaN(), "$expression $i: ${values[i]}")
            }
        }
    }

    @Test
    fun refused() = runBlocking {
        val t2m = raster("/zarr/climate_v3.zarr", "t2m")
        val global = raster("/zarr/global_v2.zarr", "value")
        fun message(block: suspend () -> Unit) = runCatching { runBlocking { block() } }.exceptionOrNull()
        // On another grid, taken onto the first's (ResampleTest), but along times of another size (6 and 2)
        val times = message { combine(listOf(RasterInput(t2m), RasterInput(global)), "x") { it[0] } }
        assertTrue(times is IllegalArgumentException && "time" in times.message!!, "$times")
        // A name the inputs do not have
        val unknown = message { combine(mapOf("t" to RasterInput(t2m)), "t - u", "x") }
        assertTrue(unknown is IllegalArgumentException && "u" in unknown.message!!, "$unknown")
        // Not an expression
        assertTrue(message { combine(mapOf("t" to RasterInput(t2m)), "t +", "x") } is IllegalArgumentException)
        // A dimension it does not have
        assertTrue(runCatching { RasterInput(t2m, mapOf("level" to 0)) }.exceptionOrNull() is IllegalArgumentException)
    }

    /**
     * A first input whose longitudes repeat the seam (0 to 360, both: 13 columns of 30 degrees in its arrays, 12 in its
     * grid) with an input on another grid (-165 to 165, between): the result on the grid of the first, read whole and by
     * a window, each cell the sum of the first there and the second resampled (nearest) there.
     */
    @Test
    fun aFirstGridRepeatingItsSeam() = runBlocking {
        suspend fun raster(lons: List<Double>, value: (Int, Int) -> Double): Raster {
            val lats = listOf(10.0, 0.0)
            val dataset = MemoryArrayDataset("t", listOf(
                MemoryVariable("lat", listOf("lat"), intArrayOf(2), lats.toDoubleArray(), mapOf("units" to "degrees_north")),
                MemoryVariable("lon", listOf("lon"), intArrayOf(lons.size), lons.toDoubleArray(), mapOf("units" to "degrees_east")),
                MemoryVariable("v", listOf("lat", "lon"), intArrayOf(2, lons.size), DoubleArray(2 * lons.size) { value(it / lons.size, it % lons.size) }),
            ))
            return Raster.of(dataset, dataset["v"]!!)!!
        }
        // The first: 1000 + 100 row + its longitude / 30 (0 and 360 the same cell)
        val seam = (0..12).map { 30.0 * it }
        val a = raster(seam) { r, c -> 1000.0 + 100 * r + (seam[c] % 360) / 30 }
        assertEquals(12, a.width)
        // The second, between the longitudes of the first: its row times 10
        val b = raster((0 until 12).map { -165.0 + 30 * it }) { r, _ -> 10.0 * r }
        val sum = combine(listOf(RasterInput(a), RasterInput(b, resampling = Resampling.NEAREST)), "sum") { it[0] + it[1] }
        val whole = sum.slice()
        val first = a.slice()
        assertEquals(first.width to first.height, whole.width to whole.height)
        for (r in 0 until whole.height) for (c in 0 until whole.width) {
            // Nearest of the second at a longitude of the first (on the edge between two of its cells: either, the same row)
            assertEquals(first[r, c] + 10.0 * r, whole[r, c].toDouble(), 1e-9, "Cell $r, $c")
        }
        val window = sum.window(emptyMap(), 0..1, 2..5)
        for (r in 0..1) for (c in 2..5) assertEquals(whole[r, c].toDouble(), window[r * 4 + c - 2], 1e-9)
    }
}
