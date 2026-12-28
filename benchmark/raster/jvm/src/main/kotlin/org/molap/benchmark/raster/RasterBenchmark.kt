/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.benchmark.raster

import kotlinx.coroutines.runBlocking
import org.macrofocus.kts.io.WKTReader
import org.molap.geotiff.GeoTiffDataset
import org.molap.io.FileSource
import org.molap.raster.MemoryRaster
import org.molap.raster.Raster
import org.molap.raster.RasterGrid
import org.molap.raster.RasterInput
import org.molap.raster.ZonalStatistic
import org.molap.raster.classify
import org.molap.raster.combine
import org.molap.raster.statistics
import org.molap.raster.valuesAt
import org.molap.raster.zonal
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.InetAddress

/**
 * MOLAP's solution of the raster benchmark (benchmark/raster/README.md): its six questions on molap-raster, each
 * answered twice (run 1 and run 2) and its time and check values appended to a time.csv in db-benchmark's format, as
 * the PostGIS solution does.
 *
 *     molap-raster-benchmark <data name> <data dir> <time.csv>
 *
 * e.g. `R1_2.4e7 build/raster-benchmark/data build/raster-benchmark/time.csv`. Loading the GeoTIFF into memory (both
 * bands, NoData as NaN), the zones and the points is not timed, as loading the tables of PostGIS is not. Every answer is
 * computed inside the timing: a raster computed when read (map algebra, reclassification) read whole into an array, the
 * statistics and the values into arrays. Each run computes its answer from the loaded rasters again.
 */
fun main(args: Array<String>) {
    require(args.size == 3) { "Usage: molap-raster-benchmark <data name> <data dir> <time.csv>" }
    RasterBenchmark(args[0], File(args[1]), File(args[2])).run()
}

/**
 * The questions of the raster benchmark on the data set [dataName] of [dataDir]; the times and check values are
 * appended to [timeCsv].
 *
 * @author Luc Girardin
 */
class RasterBenchmark(private val dataName: String, private val dataDir: File, private val timeCsv: File) {
    private val version = RasterBenchmark::class.java.`package`?.implementationVersion ?: System.getProperty("molap.version") ?: "dev"
    private val git = System.getenv("MOLAP_GIT") ?: ""
    private val machineType = System.getenv("MACHINE_TYPE") ?: "local"
    private val nodename = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("")
    private var inRows = 0

    /** An answer: its rows (cells, zones, points), its columns and its check values. */
    private class Answer(val rows: Int, val columns: Int, val check: () -> List<Number>)

    private fun question(question: String, answer: suspend () -> Answer) {
        for (run in 1..2) {
            System.gc()
            val start = System.nanoTime()
            val ans = runBlocking { answer() }
            val t = (System.nanoTime() - start) / 1e9
            val runtime = Runtime.getRuntime()
            val mem = (runtime.totalMemory() - runtime.freeMemory()) / 1024.0 / 1024.0 / 1024.0
            val chkStart = System.nanoTime()
            val chk = ans.check().joinToString(";") { str(it) }
            val chkTime = (System.nanoTime() - chkStart) / 1e9
            log(question, ans.rows, ans.columns, run, t, mem, chk, chkTime)
            println("$question, run $run: ${"%.3f".format(t)} s, ${ans.rows} rows, chk $chk")
        }
    }

    /** Answers the questions, each twice. */
    fun run() = runBlocking {
        // The bands in memory, NoData as NaN, on the grid of the GeoTIFF (Swiss LV95)
        val start = System.nanoTime()
        val dataset = GeoTiffDataset.open(FileSource(File(dataDir, "$dataName.tif").toPath()), "$dataName.tif")
        val tiff = Raster.of(dataset, dataset.dataVariables.single())!!
        val grid = tiff.grid as RasterGrid.Projected
        val band = tiff.others.single()
        val (b1, b2) = (0..1).map { k ->
            MemoryRaster.of(grid, tiff.window(mapOf(band to k), 0 until grid.height, 0 until grid.width), "b${k + 1}")
        }
        dataset.close()
        val cells = grid.width * grid.height
        inRows = cells
        val zones = File(dataDir, "${dataName}_zones.csv").readLines().drop(1).map { line ->
            val (x0, y0, x1, y1) = line.split(",").drop(1).map { it.toDouble() }
            WKTReader().read("POLYGON(($x0 $y0, $x1 $y0, $x1 $y1, $x0 $y1, $x0 $y0))")
        }
        val points = File(dataDir, "${dataName}_points.csv").readLines().drop(1).map { line -> line.split(",").let { it[1].toDouble() to it[2].toDouble() } }
        val xs = DoubleArray(points.size) { points[it].first }
        val ys = DoubleArray(points.size) { points[it].second }
        // The edges of the grid, in its coordinates (printed)
        val dx = grid.xs[1] - grid.xs[0]
        val dy = grid.ys[0] - grid.ys[1]
        val west = grid.xs.first() - dx / 2
        val east = grid.xs.last() + dx / 2
        val north = grid.ys.first() + dy / 2
        val south = grid.ys.last() - dy / 2
        println("read $dataName: ${grid.width} x ${grid.height} cells of $dx m ($west..$east, $south..$north, ${grid.crs.name}), ${zones.size} zones, ${points.size} points in ${"%.3f".format((System.nanoTime() - start) / 1e9)} s")

        val all = 0 until grid.height
        val across = 0 until grid.width
        question("summary statistics") {
            val s = b1.statistics(SUMMARY)
            Answer(1, SUMMARY.size) { SUMMARY.map { s.getValue(it) } }
        }
        question("map algebra normalized difference") {
            val nd = combine(mapOf("b1" to RasterInput(b1), "b2" to RasterInput(b2)), "(b2 - b1) / (b2 + b1)", "nd")
            val values = nd.window(emptyMap(), all, across)
            Answer(cells, 1) { countSum(values) }
        }
        question("reclassify into 5 classes") {
            val classes = b1.classify(doubleArrayOf(0.0, 20.0, 40.0, 60.0, 80.0, 100.0), name = "class")
            val values = classes.window(emptyMap(), all, across)
            Answer(cells, 1) { countSum(values) }
        }
        question("block means 10x10") {
            val blocks = b1.aggregate(emptyMap(), 10, ZonalStatistic.MEAN)
            Answer(blocks.width * blocks.height, 1) { countSum(DoubleArray(blocks.values.size) { blocks.values[it].toDouble() }) }
        }
        question("zonal statistics 10k zones") {
            val s = b1.zonal(zones, ZONAL, crs = grid.crs)
            Answer(zones.size, ZONAL.size) { ZONAL.map { statistic -> s.getValue(statistic).filter { !it.isNaN() }.sum() } }
        }
        question("values at 1M points") {
            val values = b1.valuesAt(xs, ys, crs = grid.crs)
            Answer(points.size, 1) { countSum(values) }
        }
    }

    /** The number of values (not NaN) and their sum. */
    private fun countSum(values: DoubleArray): List<Number> {
        var count = 0
        var sum = 0.0
        for (v in values) if (!v.isNaN()) { count++; sum += v }
        return listOf(count, sum)
    }

    /** A check value as db-benchmark's helpers write it: a float rounded to 3 decimals, an integer as it is. */
    private fun str(value: Number): String = when (value) {
        is Double -> when {
            value.isNaN() || value.isInfinite() -> value.toString()
            value == Math.rint(value) && kotlin.math.abs(value) < 9.0e15 -> value.toLong().toString()
            else -> BigDecimal(value).setScale(3, RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString()
        }
        else -> value.toString()
    }

    private fun log(question: String, outRows: Int, outCols: Int, run: Int, time: Double, mem: Double, chk: String, chkTime: Double) {
        val header = "nodename,batch,timestamp,task,data,in_rows,question,out_rows,out_cols,solution,version,git,fun,run,time_sec,mem_gb,cache,chk,chk_time_sec,comment,on_disk,machine_type"
        val append = timeCsv.isFile && timeCsv.length() > 0
        timeCsv.absoluteFile.parentFile.mkdirs()
        val row = listOf(
            nodename, System.getenv("BATCH") ?: "", "%.3f".format(System.currentTimeMillis() / 1000.0), "raster", dataName, inRows, question,
            outRows, outCols, "molap", version, git, "molap-raster", run, round3(time), round3(mem), "TRUE", chk, round3(chkTime), "",
            "FALSE", machineType,
        ).joinToString(",")
        if (append) timeCsv.appendText(row + "\n") else timeCsv.writeText(header + "\n" + row + "\n")
    }

    private fun round3(v: Double) = BigDecimal(v).setScale(3, RoundingMode.HALF_EVEN).toPlainString()

    private companion object {
        /** The statistics of the whole raster, in the order of PostGIS's ST_SummaryStats. */
        val SUMMARY = listOf(ZonalStatistic.COUNT, ZonalStatistic.SUM, ZonalStatistic.MEAN, ZonalStatistic.STDEV, ZonalStatistic.MIN, ZonalStatistic.MAX)

        /** The statistics of each zone, their sums over the zones the check values. */
        val ZONAL = listOf(ZonalStatistic.COUNT, ZonalStatistic.SUM, ZonalStatistic.MEAN, ZonalStatistic.MIN, ZonalStatistic.MAX)
    }
}
