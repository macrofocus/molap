/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.raster

import org.molap.zarr.FileZarrStore
import org.molap.zarr.ZarrDataset
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.io.WKTReader
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.index.IntegerRangeUniqueIndex
import java.io.File
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Series of places from a raster over the store of resources/series (generate.py): 48 hours of a
 * temperature and a precipitation over Switzerland, in chunks of 24 hours. The means and sums within the 26 cantons
 * of Natural Earth at every hour as exactextract's, the values at four cities as xarray's; over the time, the same as
 * step by step, read whole or region by region, in blocks of steps.
 */
class SeriesTest {
    private val dataset = runBlocking { ZarrDataset.open(FileZarrStore(File(javaClass.getResource("/series/series_v2.zarr")!!.toURI()).toPath())) }
    private val t2m = runBlocking { Raster.of(dataset, dataset["t2m"]!!)!! }
    private val tp = runBlocking { Raster.of(dataset, dataset["tp"]!!)!! }
    private val expected: JsonObject = Json.parseToJsonElement(javaClass.getResource("/series/expected.json")!!.readText()).jsonObject
    private val cantons: Map<String, Geometry> = expected.getValue("cantons").jsonObject.mapValues { WKTReader().read(it.value.jsonPrimitive.content) }

    @AfterTest
    fun reset() {
        overValues = 8_000_000L
    }

    private fun close(got: Double, want: Double, tolerance: Double) = if (want.isNaN()) got.isNaN() else abs(got - want) <= tolerance * maxOf(1.0, abs(want))

    private fun numbers(array: kotlinx.serialization.json.JsonElement) = array.jsonArray.map { if (it is JsonNull) Double.NaN else it.jsonPrimitive.double }

    @Test
    fun timeAndCellMethods() = runBlocking {
        assertEquals("time", t2m.timeDimension)
        assertEquals("point", t2m.cellMethod("time"))
        assertEquals("sum", tp.cellMethod("time"))
        val times = t2m.coordinateOf("time")
        assertEquals(48, times.size)
        assertEquals(Instant.parse("2024-01-01T00:00:00Z"), times.first())
        assertEquals(Instant.parse("2024-01-02T23:00:00Z"), times.last())
        assertEquals(listOf(Instant.parse("2024-01-01T23:00:00Z"), Instant.parse("2024-01-02T00:00:00Z")), t2m.coordinateOf("time", 23..24))
    }

    @Test
    fun cellMethodsParsed() {
        fun method(methods: String, dimension: String) = Regex("((?:[A-Za-z_][\\w-]*\\s*:\\s*)+)([A-Za-z_]\\w*)").findAll(methods)
            .firstOrNull { m -> dimension in m.groupValues[1].split(':').map { it.trim() } }?.groupValues?.get(2)
        // As Raster.cellMethod reads them: several names before a method, several methods, comments
        assertEquals("mean", method("lat: lon: mean time: sum", "lon"))
        assertEquals("sum", method("lat: lon: mean time: sum", "time"))
        assertEquals("maximum", method("time: maximum within days (interval: 1 day)", "time"))
    }

    /** windowOver across the chunks of 24 hours: each step as window gives it. */
    @Test
    fun windowOverIsWindowStepByStep() = runBlocking {
        val rows = 2..7
        val columns = 3..12
        val over = t2m.windowOver("time", 20..30, emptyMap(), rows, columns)
        val cells = rows.count() * columns.count()
        for (s in 20..30) {
            val one = t2m.window(mapOf("time" to s), rows, columns)
            for (i in one.indices) assertTrue(close(over[(s - 20) * cells + i], one[i], 0.0), "Step $s, cell $i")
        }
    }

    @Test
    fun meansAndSumsOfTheCantonsAsExactextract() = runBlocking {
        val names = cantons.keys.toList()
        val means = t2m.zonalOver("time", cantons.values.toList(), listOf(ZonalStatistic.MEAN)).getValue(ZonalStatistic.MEAN)
        val sums = tp.zonalOver("time", cantons.values.toList(), listOf(ZonalStatistic.SUM)).getValue(ZonalStatistic.SUM)
        assertEquals(48, means.size)
        for ((k, name) in names.withIndex()) {
            val wantMeans = numbers(expected.getValue("t2m mean").jsonObject.getValue(name))
            val wantSums = numbers(expected.getValue("tp sum").jsonObject.getValue(name))
            for (step in 0 until 48) {
                // exactextract's coverage fractions and cell areas are floats of 32 bits (ZonalTest)
                assertTrue(close(means[step][k], wantMeans[step], 1e-7), "$name at $step: mean ${means[step][k]}, exactextract ${wantMeans[step]}")
                assertTrue(close(sums[step][k], wantSums[step], 1e-7), "$name at $step: sum ${sums[step][k]}, exactextract ${wantSums[step]}")
            }
        }
    }

    @Test
    fun valuesAtCitiesAsXarray() = runBlocking {
        val points = expected.getValue("points").jsonObject
        val longitudes = points.values.map { it.jsonObject.getValue("longitude").jsonPrimitive.double }.toDoubleArray()
        val latitudes = points.values.map { it.jsonObject.getValue("latitude").jsonPrimitive.double }.toDoubleArray()
        for ((interpolation, key) in listOf(Interpolation.NEAREST to "nearest", Interpolation.BILINEAR to "bilinear")) {
            val values = t2m.valuesAtOver("time", longitudes, latitudes, interpolation = interpolation)
            for ((k, city) in points.keys.withIndex()) {
                val want = numbers(points.getValue(city).jsonObject.getValue(key))
                for (step in 0 until 48) assertTrue(close(values[step][k], want[step], 1e-9), "$city, $key at $step: ${values[step][k]}, xarray ${want[step]}")
            }
        }
    }

    /** Over the time as step by step, whatever the reading: all at once, in blocks of a few steps, region by region. */
    @Test
    fun overTimeIsStepByStep() = runBlocking {
        val polygons = cantons.values.toList() + listOf(null, WKTReader().read("POLYGON ((0 0, 1 0, 1 1, 0 0))"))
        val longitudes = doubleArrayOf(8.54, 7.45, 6.14, 8.95, 0.0, 9.99)
        val latitudes = doubleArrayOf(47.37, 46.95, 46.2, 46.0, 0.0, 47.99)
        val steps = 3..44
        for (values in listOf(8_000_000L, 2_000L, 40L)) {
            overValues = values
            val zonal = t2m.zonalOver("time", polygons, steps = steps)
            val nearest = t2m.valuesAtOver("time", longitudes, latitudes, steps = steps)
            val bilinear = t2m.valuesAtOver("time", longitudes, latitudes, interpolation = Interpolation.BILINEAR, steps = steps)
            for (s in steps) {
                val indices = mapOf("time" to s)
                val one = t2m.zonal(polygons, indices = indices)
                for ((statistic, byStep) in zonal) for (p in polygons.indices) {
                    assertTrue(close(byStep[s - steps.first][p], one.getValue(statistic)[p], 0.0), "$values: $statistic of $p at $s: ${byStep[s - steps.first][p]}, ${one.getValue(statistic)[p]}")
                }
                val atNearest = t2m.valuesAt(longitudes, latitudes, indices)
                val atBilinear = t2m.valuesAt(longitudes, latitudes, indices, Interpolation.BILINEAR)
                for (i in longitudes.indices) {
                    assertTrue(close(nearest[s - steps.first][i], atNearest[i], 0.0), "$values: nearest $i at $s")
                    assertTrue(close(bilinear[s - steps.first][i], atBilinear[i], 0.0), "$values: bilinear $i at $s")
                }
            }
        }
    }

    @Test
    fun tableOfCantonsByHours() = runBlocking {
        val names = cantons.keys.toList()
        val places = ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, names.size - 1), listOf("name" to DictionaryColumn(IntArray(names.size) { it }, names, String::class)))
        val times = t2m.coordinateOf("time")
        val means = t2m.zonalOver("time", cantons.values.toList(), listOf(ZonalStatistic.MEAN)).getValue(ZonalStatistic.MEAN)
        val table = seriesTable(places, places.rows().toList(), listOf("name"), "time", times, mapOf("t2m mean (degC)" to means))
        assertEquals(names.size * 48, table.rowCount)
        assertEquals(listOf("name", "time", "t2m mean (degC)"), table.columns().toList())
        // Place after place, each with its hours in order
        val row = 2 * 48 + 5
        assertEquals(names[2], table.getValueAt(row, "name"))
        assertEquals(times[5], table.getValueAt(row, "time"))
        assertEquals(means[5][2], table.getValueAt(row, "t2m mean (degC)"))
        assertEquals(Instant::class, table.getColumnClass("time"))
    }
}
