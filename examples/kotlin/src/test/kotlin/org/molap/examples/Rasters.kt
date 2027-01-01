/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.io.WKTReader
import org.molap.array.ArrayLocations
import org.molap.array.ArraySelection
import org.molap.array.ArraySlice
import org.molap.array.closeAll
import org.molap.dataframe.add
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.geometry.CoordinateSystem
import org.molap.geotiff.GeoTiffDataset
import org.molap.io.FileSource
import org.molap.io.HttpSource
import org.molap.netcdf.NetcdfDataset
import org.molap.raster.Interpolation
import org.molap.raster.PolygonCells
import org.molap.raster.Raster
import org.molap.raster.RasterGrid
import org.molap.raster.RasterInput
import org.molap.raster.Resampling
import org.molap.raster.ZonalStatistic
import org.molap.raster.classify
import org.molap.raster.combine
import org.molap.raster.coordinateOf
import org.molap.raster.lonLat
import org.molap.raster.projected
import org.molap.raster.rasterize
import org.molap.raster.resample
import org.molap.raster.seriesTable
import org.molap.raster.statistics
import org.molap.raster.valuesAt
import org.molap.raster.zonal
import org.molap.raster.zonalOver
import org.molap.zarr.ZarrDataset
import org.molap.zarr.ZarrStore
import org.molap.zarr.open
import java.io.File
import java.net.InetSocketAddress
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The rasters are those of the tests of molap-raster (build.gradle.kts copies them into the resources, in `rasters`). */
class Rasters {
    private val folder = File(Rasters::class.java.classLoader.getResource("rasters")!!.toURI())
    private val climate = File(folder, "climate_v3.zarr").path

    // tag::places[]
    val wkt = WKTReader()

    // cities as points and zones as polygons, in longitudes and latitudes (WGS 84)
    val cities = columnStoreOf(
        "city" to dataColumnOf("Zurich", "Geneva", "Bern"),
        "longitude" to dataColumnOf(8.5417, 6.1432, 7.4474),
        "latitude" to dataColumnOf(47.3769, 46.2044, 46.9480),
    )
    val zones = columnStoreOf(
        "zone" to dataColumnOf("north", "south-west"),
        "geometry" to dataColumnOf(Geometry::class, listOf(
            wkt.read("POLYGON ((7 47.2, 9.5 47.2, 9.5 47.9, 7 47.9, 7 47.2))"),
            wkt.read("POLYGON ((5.9 46, 7.8 46, 7.8 47.2, 5.9 47.2, 5.9 46))"),
        )),
    )
    // end::places[]

    private fun near(expected: Double, actual: Any?, tolerance: Double = 1e-6) =
        assertTrue(abs(actual as Double - expected) < tolerance, "$actual, not $expected")

    private suspend fun temperature(): Raster = ZarrDataset.open(ZarrStore.open(climate)).let { Raster.of(it, it["t2m"]!!)!! }

    @Test
    fun open(): Unit = runBlocking {
        // tag::open[]
        // a Zarr store: a folder, a zip, or an https://, s3:// or gs:// address
        val dataset = ZarrDataset.open(ZarrStore.open(climate))
        println(dataset.dimensions)                              // {lat=11, lon=21, time=6}
        println(dataset.dataVariables.map { it.name })           // [t2m, tp]

        // a variable on its grid
        val temperature = Raster.of(dataset, dataset["t2m"]!!)!!
        println("${temperature.width} × ${temperature.height}")  // 21 × 11
        println(temperature.others)                              // [time]
        // end::open[]
        assertEquals("{lat=11, lon=21, time=6}", dataset.dimensions.toString())
        assertEquals(listOf("t2m", "tp"), dataset.dataVariables.map { it.name })
        assertEquals("21 × 11", "${temperature.width} × ${temperature.height}")
        assertEquals(listOf("time"), temperature.others)
    }

    @Test
    fun formats(): Unit = runBlocking {
        val file = File(folder, "wgs84_cog.tif")
        val bytes = file.readBytes()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        // A web server that answers ranges, as those of the public archives
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0).apply {
            createContext("/world.tif") { exchange ->
                val range = exchange.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.split('-')?.map { it.toInt() }
                exchange.use {
                    if (exchange.requestMethod == "HEAD") {
                        exchange.responseHeaders.add("Content-Length", "${bytes.size}")
                        exchange.sendResponseHeaders(200, -1)
                    } else {
                        val part = if (range == null) bytes else bytes.copyOfRange(range[0], range[1] + 1)
                        if (range != null) exchange.responseHeaders.add("Content-Range", "bytes ${range[0]}-${range[1]}/${bytes.size}")
                        asked.incrementAndGet()
                        exchange.sendResponseHeaders(if (range == null) 200 else 206, part.size.toLong())
                        exchange.responseBody.write(part)
                    }
                }
            }
            start()
        }
        val url = "http://localhost:${server.address.port}/world.tif"
        val path = File(folder, "climate_nc4.nc").path
        val tiff = file.toPath()
        try {
            // tag::formats[]
            // a GeoTIFF; from a web server, only the tiles it needs are downloaded
            val local = GeoTiffDataset.open(FileSource(tiff), "world.tif")
            val remote = GeoTiffDataset.open(HttpSource.open(url), "world.tif")

            // a NetCDF file (on the JVM): its groups by name, the root's is ""
            val netcdf = NetcdfDataset.open(path).getValue("")
            // end::formats[]
            val a = Raster.of(local, local.dataVariables.single())!!.slice()
            val b = Raster.of(remote, remote.dataVariables.single())!!.slice()
            assertTrue(a.values.contentEquals(b.values))
            assertTrue(asked.get() > 0)
            assertEquals(setOf("t2m", "tp"), netcdf.dataVariables.map { it.name }.toSet())
            listOf(local, remote, netcdf).forEach { it.close() }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun locations(): Unit = runBlocking {
        // tag::locations[]
        // a folder, a zip, a file or an address, of any of the formats; after the "#", what to read of it
        val location = "$climate#vars=t2m;time=1;lat=0:11:2"
        val datasets = ArrayLocations.openDatasets(location)
        val selection = ArraySelection.parse(ArrayLocations.fragment(location)!!)!!
        val cells = datasets.getValue(selection.group).toDataFrame(selection.variables, selection.slices)
        // end::locations[]
        assertEquals("climate_v3", ArrayLocations.name(location))
        assertEquals(6 * 21, cells.rowCount)
        closeAll(datasets.values)
    }

    @Test
    fun table(): Unit = runBlocking {
        // tag::table[]
        val dataset = ZarrDataset.open(ZarrStore.open(climate))

        // the second time, every other latitude: a row per cell
        val cells = dataset.toDataFrame(
            slices = mapOf("time" to ArraySlice.index(1), "lat" to ArraySlice(0, 11, step = 2)),
        )
        println(cells.columns().toList())                        // [time, lat, lon, t2m, tp]
        println(cells.rowCount)                                  // 126
        // end::table[]
        assertEquals(listOf("time", "lat", "lon", "t2m", "tp"), cells.columns().toList())
        assertEquals(126, cells.rowCount)
        near(10.5, cells.getValueAt(0, "t2m"))
        dataset.close()
    }

    @Test
    fun read(): Unit = runBlocking {
        val temperature = temperature()
        // tag::read[]
        // one time, whole: rows from the north, columns from the west
        val slice = temperature.slice(mapOf("time" to 2))
        println(slice[0, 0])                                     // 11.0
        println(slice.valueAt(latitude = 47.0, longitude = 8.0)) // about 10.9

        // the mean of each block of 4 × 4 cells
        val coarse = temperature.aggregate(mapOf("time" to 2), factor = 4)
        println("${coarse.width} × ${coarse.height}")            // 6 × 3

        // the whole raster at that time
        val all = temperature.statistics(
            listOf(ZonalStatistic.MIN, ZonalStatistic.MEAN, ZonalStatistic.MAX),
            mapOf("time" to 2),
        )
        // end::read[]
        near(11.0, slice[0, 0].toDouble(), 1e-5)
        near(10.9, slice.valueAt(47.0, 8.0), 1e-5)
        assertEquals(6 to 3, coarse.width to coarse.height)
        near(8.5, all[ZonalStatistic.MIN])
        near(13.0, all[ZonalStatistic.MAX])
    }

    @Test
    fun algebra(): Unit = runBlocking {
        val temperature = temperature()
        // tag::algebra[]
        // in kelvins, at every time
        val kelvins = combine(
            mapOf("t" to RasterInput(temperature)), "t + 273.15", "kelvins", mapOf("units" to "K"),
        )

        // from the first time to the last: the same raster twice, each at a time of its own
        val change = combine(
            mapOf(
                "first" to RasterInput(temperature, mapOf("time" to 0)),
                "last" to RasterInput(temperature, mapOf("time" to 5)),
            ),
            "last - first", "change",
        )

        // 1 below 9 °C, 2 from 9 to 11, 3 from 11 on
        val classes = temperature.classify(
            doubleArrayOf(-50.0, 9.0, 11.0, 50.0), indices = mapOf("time" to 0),
        )
        // end::algebra[]
        assertEquals(6, kelvins.size("time"))
        near(284.15, kelvins.slice(mapOf("time" to 2))[0, 0].toDouble(), 1e-3)
        near(2.5, change.slice()[5, 5].toDouble(), 1e-5)
        assertTrue(change.slice()[0, 0].isNaN())
        assertEquals(setOf(1f, 2f, 3f), classes.slice().values.filter { !it.isNaN() }.toSet())
    }

    @Test
    fun zonalStatistics(): Unit = runBlocking {
        val temperature = temperature()
        // tag::zonal[]
        val polygons = List(zones.rowCount) { zones.getValueAt(it, "geometry") as Geometry }
        val within = temperature.zonal(
            polygons, listOf(ZonalStatistic.MEAN, ZonalStatistic.AREA), mapOf("time" to 2),
        )

        val withStatistics = zones.add {
            column("mean") { within.getValue(ZonalStatistic.MEAN)[it.index] }
            column("km²") { within.getValue(ZonalStatistic.AREA)[it.index] / 1e6 }
        }
        // end::zonal[]
        println("zonal: ${withStatistics.valuesOf("mean")} ${withStatistics.valuesOf("km²")}")
        near(11.0 - 0.45 + 0.1 * (8.25 - 5.75) / 0.25, withStatistics.getValueAt(0, "mean"), 0.02)
        // 2.5° × 0.7° at 47.55° north, on the sphere
        near(2.5 * 0.7 * 111.319 * 111.319 * Math.cos(Math.toRadians(47.55)), withStatistics.getValueAt(0, "km²"), 5.0)
    }

    @Test
    fun points(): Unit = runBlocking {
        val temperature = temperature()
        // tag::points[]
        val rows = 0 until cities.rowCount
        val longitudes = rows.map { cities.getValueAt(it, "longitude") as Double }.toDoubleArray()
        val latitudes = rows.map { cities.getValueAt(it, "latitude") as Double }.toDoubleArray()

        // the cell holding each city, or linear between the four around it
        val nearest = temperature.valuesAt(longitudes, latitudes, mapOf("time" to 1))
        val between = temperature.valuesAt(
            longitudes, latitudes, mapOf("time" to 1), Interpolation.BILINEAR,
        )

        val withTemperature = cities.add("temperature") { between[it.index] }
        // end::points[]
        near(11.1, nearest[0])
        near(10.5 - (48 - 47.3769) + 0.4 * (8.5417 - 5.75), withTemperature.getValueAt(0, "temperature"))
    }

    @Test
    fun series(): Unit = runBlocking {
        val temperature = temperature()
        val polygons = List(zones.rowCount) { zones.getValueAt(it, "geometry") as Geometry }
        // tag::series[]
        // the mean of each zone at every time, then a row per zone and time
        val byTime = temperature.zonalOver("time", polygons, listOf(ZonalStatistic.MEAN))
        val series = seriesTable(
            places = zones, placeRows = listOf(0, 1), placeColumns = listOf("zone"),
            stepName = "time", steps = temperature.coordinateOf("time"),
            values = mapOf("temperature" to byTime.getValue(ZonalStatistic.MEAN)),
        )
        println(series.columns().toList())                       // [zone, time, temperature]
        println(series.rowCount)                                 // 12
        // end::series[]
        assertEquals(listOf("zone", "time", "temperature"), series.columns().toList())
        assertEquals(12, series.rowCount)
        assertEquals("2024-01-01T06:00:00Z", series.getValueAt(1, "time").toString())
        near(0.5, series.getValueAt(1, "temperature") as Double - series.getValueAt(0, "temperature") as Double)
    }

    @Test
    fun grids(): Unit = runBlocking {
        val temperature = temperature()
        val polygons = List(zones.rowCount) { zones.getValueAt(it, "geometry") as Geometry }
        // tag::grids[]
        // onto cells of 10 km in the Swiss coordinates (LV95)
        val lv95 = CoordinateSystem.epsg(2056)
        val swiss = RasterGrid.projected(
            lv95, west = 2_480_000.0, south = 1_070_000.0, east = 2_840_000.0, north = 1_300_000.0,
            columns = 36, rows = 23,
        )
        val onSwissGrid = temperature.resample(swiss, Resampling.BILINEAR)

        // the zones as a raster of their numbers, in the cells whose centers they hold
        val grid = RasterGrid.lonLat(5.5, 45.5, 11.0, 48.0, columns = 110, rows = 50)
        val zoneOfCell = grid.rasterize(
            polygons, doubleArrayOf(1.0, 2.0), ZonalStatistic.MAX, PolygonCells.CENTERS,
            name = "zone",
        )
        // end::grids[]
        assertEquals(36 to 23, onSwissGrid.width to onSwissGrid.height)
        assertEquals(listOf("time"), onSwissGrid.others)
        // Near Zurich (2683000, 1247000), between the four cells around
        near(10.5 - (48 - 47.3769) + 0.4 * (8.5417 - 5.75), onSwissGrid.slice(mapOf("time" to 1)).valueAt(47.3769, 8.5417), 0.1)
        assertEquals(1.0, zoneOfCell.slice().valueAt(47.5, 8.0))
        assertEquals(2.0, zoneOfCell.slice().valueAt(46.5, 7.0))
        assertTrue(zoneOfCell.slice().valueAt(46.0, 10.0).isNaN())
    }
}
