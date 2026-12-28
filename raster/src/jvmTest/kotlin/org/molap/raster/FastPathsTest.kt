/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.raster

import kotlinx.coroutines.runBlocking
import org.macrofocus.kts.io.WKTReader
import org.molap.geometry.CoordinateSystem
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The operations on rasters held in memory, which read the values where they are and compute in parallel (window,
 * [statistics], aggregate, [zonal], [valuesAt], the arithmetic of [combine] and [classify]), give what the same raster
 * gives read through a derived variable (a copy computed as read: the general path), and what is computed here by hand:
 * on a projected grid, on a grid of latitudes and longitudes, and with a variable of three dimensions stored in another
 * order (its rows and columns not contiguous).
 */
class FastPathsTest {
    /** A value of a few hundreds, none in about one cell of nine. */
    private fun value(r: Int, c: Int, t: Int = 0): Double =
        if ((r * 7 + c * 3 + t) % 9 == 0) Double.NaN else 50.0 + 40 * sin(r * 0.37 + c * 0.11 + t) + r * 0.5 - c * 0.25

    private val height = 37
    private val width = 53

    /** On LV95, cells of 100 m. */
    private val projected: Raster = runBlocking {
        val grid = RasterGrid.projected(CoordinateSystem.epsg(2056), 2_600_000.0, 1_200_000.0, 2_600_000.0 + 100 * width, 1_200_000.0 + 100 * height, width, height)
        MemoryRaster.of(grid, DoubleArray(height * width) { value(it / width, it % width) }, "v")
    }

    /** Latitudes from the north (from 60 to about 41.5) and longitudes from 5 east, cells of half a degree. */
    private val lats = DoubleArray(height) { 60.0 - 0.5 * it }
    private val lons = DoubleArray(width) { 5.0 + 0.5 * it }

    private fun lonLat(values: MemoryVariable): Raster = runBlocking {
        val dataset = MemoryArrayDataset("t", listOf(
            MemoryVariable("lat", listOf("lat"), intArrayOf(height), lats, mapOf("units" to "degrees_north")),
            MemoryVariable("lon", listOf("lon"), intArrayOf(width), lons, mapOf("units" to "degrees_east")),
            values,
        ))
        Raster.of(dataset, values)!!
    }

    private val geographic = lonLat(MemoryVariable("v", listOf("lat", "lon"), intArrayOf(height, width), DoubleArray(height * width) { value(it / width, it % width) }))

    /** Three times, stored as longitude, time, latitude. */
    private val times = 3
    private val transposed = lonLat(MemoryVariable("v", listOf("lon", "time", "lat"), intArrayOf(width, times, height),
        DoubleArray(width * times * height) { i -> value(i % height, i / (times * height), i / height % times) }))

    /** [raster] through a derived variable: read by the general path. */
    private suspend fun general(raster: Raster, indices: Map<String, Int> = emptyMap()): Raster =
        combine(listOf(RasterInput(raster, indices)), "copy") { it[0] }

    private fun close(want: Double, got: Double, what: String, tolerance: Double = 1e-9) {
        if (want.isNaN()) assertTrue(got.isNaN(), "$what: $got, not NaN") else
            assertTrue(abs(got - want) <= tolerance * maxOf(1.0, abs(want)), "$what: $got, not $want")
    }

    @Test
    fun theRastersAreHeldInMemory() = runBlocking {
        for (raster in listOf(projected, geographic, transposed)) assertTrue(raster.direct(mapOf()) != null || raster === transposed)
        assertTrue(transposed.direct(mapOf("time" to 1))?.rowsContiguous == false)
        assertNull(general(projected).direct(emptyMap()))
    }

    @Test
    fun windows() = runBlocking {
        for (t in 0 until times) {
            val indices = mapOf("time" to t)
            for (raster in listOf(transposed, general(transposed, indices))) {
                val w = raster.window(if (raster === transposed) indices else emptyMap(), 3..20, 7..40)
                for (r in 3..20) for (c in 7..40) close(value(r, c, t), w[(r - 3) * 34 + c - 7], "time $t, cell $r, $c")
            }
        }
        val whole = projected.window(emptyMap(), 0 until height, 0 until width)
        for (r in 0 until height) for (c in 0 until width) close(value(r, c), whole[r * width + c], "cell $r, $c")
    }

    @Test
    fun statisticsAreTheZonalOfTheWholeGrid() = runBlocking {
        for ((raster, indices) in listOf(projected to emptyMap(), geographic to emptyMap(), transposed to mapOf("time" to 2))) {
            val geometry = GridGeometry(raster.grid)
            val (west, east) = geometry.xEdges.first() to geometry.xEdges.last()
            val (south, north) = geometry.yEdges.last() to geometry.yEdges.first()
            val whole = WKTReader().read("POLYGON(($west $south, $east $south, $east $north, $west $north, $west $south))")
            val crs = (raster.grid as? RasterGrid.Projected)?.crs
            val zonal = raster.zonal(listOf(whole), indices = indices, crs = crs)
            val ours = raster.statistics(indices = indices)
            val read = general(raster, indices).statistics()
            for (statistic in ZonalStatistic.entries) {
                close(zonal.getValue(statistic)[0], ours.getValue(statistic), "$statistic of ${raster.grid}")
                close(ours.getValue(statistic), read.getValue(statistic), "$statistic read of ${raster.grid}")
            }
        }
    }

    @Test
    fun blocks() = runBlocking {
        for ((raster, indices) in listOf(projected to emptyMap(), geographic to emptyMap(), transposed to mapOf("time" to 1))) {
            val copy = general(raster, indices)
            for (statistic in listOf(ZonalStatistic.MEAN, ZonalStatistic.SUM, ZonalStatistic.COUNT, ZonalStatistic.MIN, ZonalStatistic.MAX)) {
                for (factor in listOf(1, 4, 10)) {
                    val ours = raster.aggregate(indices, factor, statistic)
                    val want = copy.aggregate(emptyMap(), factor, statistic)
                    assertEquals(want.width to want.height, ours.width to ours.height)
                    for (i in want.values.indices) close(want.values[i].toDouble(), ours.values[i].toDouble(), "$statistic of block $i by $factor")
                    close(want.min, ours.min, "minimum")
                    close(want.max, ours.max, "maximum")
                    // In part
                    val part = raster.aggregate(indices, factor, statistic, 5..30, 2..44)
                    val partWant = copy.aggregate(emptyMap(), factor, statistic, 5..30, 2..44)
                    for (i in partWant.values.indices) close(partWant.values[i].toDouble(), part.values[i].toDouble(), "$statistic of block $i by $factor in part")
                }
            }
        }
    }

    @Test
    fun zones() = runBlocking {
        val random = Random(17)
        for ((raster, indices) in listOf(projected to emptyMap(), geographic to emptyMap(), transposed to mapOf("time" to 0))) {
            val geometry = GridGeometry(raster.grid)
            fun x(f: Double) = geometry.xEdges.first() + f * (geometry.xEdges.last() - geometry.xEdges.first())
            fun y(f: Double) = geometry.yEdges.last() + f * (geometry.yEdges.first() - geometry.yEdges.last())
            val polygons = List(60) {
                val (ax, ay) = x(random.nextDouble(-0.1, 1.0)) to y(random.nextDouble(-0.1, 1.0))
                val (bx, by) = x(random.nextDouble(-0.1, 1.1)) to y(random.nextDouble(-0.1, 1.1))
                val (cx, cy) = x(random.nextDouble(0.0, 1.1)) to y(random.nextDouble(0.0, 1.1))
                WKTReader().read("POLYGON(($ax $ay, $bx $by, $cx $cy, $ax $ay))")
            } + listOf(null)
            val crs = (raster.grid as? RasterGrid.Projected)?.crs
            val ours = raster.zonal(polygons, indices = indices, crs = crs)
            val want = general(raster, indices).zonal(polygons, crs = crs)
            for (statistic in ZonalStatistic.entries) for (p in polygons.indices) {
                close(want.getValue(statistic)[p], ours.getValue(statistic)[p], "$statistic of zone $p on ${raster.grid}", 1e-12)
            }
        }
    }

    @Test
    fun points() = runBlocking {
        val random = Random(5)
        for ((raster, indices) in listOf(projected to emptyMap(), geographic to emptyMap(), transposed to mapOf("time" to 2))) {
            val geometry = GridGeometry(raster.grid)
            val xs = DoubleArray(40_000) { geometry.xEdges.first() + random.nextDouble(-0.05, 1.05) * (geometry.xEdges.last() - geometry.xEdges.first()) }
            val ys = DoubleArray(xs.size) { geometry.yEdges.last() + random.nextDouble(-0.05, 1.05) * (geometry.yEdges.first() - geometry.yEdges.last()) }
            // Points without coordinates: none
            xs[7] = Double.NaN
            ys[11] = Double.NaN
            val crs = (raster.grid as? RasterGrid.Projected)?.crs
            val copy = general(raster, indices)
            for (interpolation in Interpolation.entries) {
                val ours = raster.valuesAt(xs, ys, indices, interpolation, crs)
                val want = copy.valuesAt(xs, ys, emptyMap(), interpolation, crs)
                for (i in xs.indices) close(want[i], ours[i], "$interpolation at point $i on ${raster.grid}", 1e-12)
                assertTrue(ours[7].isNaN() && ours[11].isNaN())
            }
        }
    }

    @Test
    fun fractionsOnAxes() {
        val regular = DoubleArray(100) { 7.5 - 0.25 * it }
        val irregular = DoubleArray(100) { 7.5 - 0.25 * it - 0.001 * it * it }
        assertTrue(!regularStep(regular).isNaN())
        assertTrue(regularStep(irregular).isNaN())
        for (axis in listOf(regular, irregular)) for (v in listOf(7.6, 7.5, 3.3, -16.0, -17.0)) {
            val step = regularStep(axis)
            val ours = if (step.isNaN()) fraction(axis, v) else (v - axis[0]) / step
            close(fraction(axis, v), ours, "fraction of $v", 1e-9)
        }
    }

    @Test
    fun arithmetic() = runBlocking {
        val other = projected.grid.let { grid -> MemoryRaster.of(grid, DoubleArray(height * width) { value(it / width + 3, it % width + 1) }, "w") }
        val inputs = mapOf("a" to RasterInput(projected), "b" to RasterInput(other))
        val expressions = mapOf<String, (Double, Double) -> Double>(
            "(b - a) / (b + a)" to { a, b -> (b - a) / (b + a) },
            "a * (2 + 3) - b / 4" to { a, b -> a * 5 - b / 4 },
            "a - 7" to { a, _ -> a - 7 },
            "10 / a" to { a, _ -> 10 / a },
            // Not compiled: per cell
            "a ^ 2 + b" to { a, b -> Math.pow(a, 2.0) + b },
        )
        for ((expression, f) in expressions) {
            val result = combine(inputs, expression, "r")
            val ours = result.window(emptyMap(), 0 until height, 0 until width)
            for (r in 0 until height) for (c in 0 until width) {
                close(f(value(r, c), value(r + 3, c + 1)), ours[r * width + c], "$expression at $r, $c", 1e-12)
            }
            // A window within
            val part = result.window(emptyMap(), 4..9, 11..30)
            for (r in 4..9) for (c in 11..30) close(ours[r * width + c], part[(r - 4) * 20 + c - 11], "$expression in part at $r, $c", 0.0)
        }
        // Of an input stored in another order, at an index
        val nd = combine(mapOf("a" to RasterInput(transposed, mapOf("time" to 1)), "b" to RasterInput(geographic)), "(b - a) / (b + a)", "nd")
        val ours = nd.window(emptyMap(), 0 until height, 0 until width)
        for (r in 0 until height) for (c in 0 until width) {
            val a = value(r, c, 1)
            val b = value(r, c)
            close((b - a) / (b + a), ours[r * width + c], "transposed at $r, $c", 1e-12)
        }
    }

    @Test
    fun classes() = runBlocking {
        val breaks = doubleArrayOf(20.0, 40.0, 60.0, 80.0)
        fun classOf(v: Double): Double = when {
            v.isNaN() || v < 20.0 || v > 80.0 -> Double.NaN
            v < 40.0 -> 1.0
            v < 60.0 -> 2.0
            else -> 3.0
        }
        for ((raster, indices) in listOf(projected to emptyMap(), transposed to mapOf("time" to 2))) {
            val ours = raster.classify(breaks, indices = indices).window(emptyMap(), 0 until height, 0 until width)
            val t = indices["time"] ?: 0
            for (r in 0 until height) for (c in 0 until width) close(classOf(value(r, c, t)), ours[r * width + c], "class at $r, $c", 0.0)
        }
        // The bounds, classes of their own
        val edges = MemoryRaster.of(projected.grid, DoubleArray(height * width) { doubleArrayOf(20.0, 40.0, 80.0, 19.999, 80.001, Double.NaN)[it % 6] }, "e")
        val classes = edges.classify(breaks, doubleArrayOf(-1.0, 0.0, 1.0)).window(emptyMap(), 0..0, 0..5)
        val want = doubleArrayOf(-1.0, 0.0, 1.0, Double.NaN, Double.NaN, Double.NaN)
        for (i in 0..5) close(want[i], classes[i], "class of edge $i", 0.0)
    }
}
