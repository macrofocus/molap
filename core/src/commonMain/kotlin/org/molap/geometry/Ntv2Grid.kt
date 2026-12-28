/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * A grid of datum shifts in the NTv2 format (a .gsb file, as Canada's NTv2_0, Switzerland's CHENyx06, Great Britain's
 * OSTN15, Germany's BETA2007, France's ntf_r93), read from its bytes ([parse], either byte order): the shifts of
 * latitude and longitude from the datum [from] to the datum [to] at the nodes of its sub-grids, finer ones nested in
 * coarser ones. Between the nodes, the shifts are interpolated bilinearly in the finest sub-grid that holds the point,
 * as the NTv2 specification and PROJ do; [inverse] finds the point the shift takes to a given one, by iteration.
 *
 * @author Luc Girardin
 */
class Ntv2Grid private constructor(
    private val grids: List<SubGrid>,
    /** The name of the datum the grid shifts from (SYSTEM_F). */
    val from: String,
    /** The name of the datum the grid shifts to (SYSTEM_T). */
    val to: String,
) : DatumGrid {
    /** A sub-grid: its extent in seconds (longitudes positive west, as NTv2), its spacing and its shifts (seconds). */
    private class SubGrid(
        val name: String,
        val parent: String,
        val south: Double,
        val north: Double,
        val east: Double,
        val west: Double,
        val latitudeStep: Double,
        val longitudeStep: Double,
        val rows: Int,
        val columns: Int,
        val latitudeShifts: FloatArray,
        val longitudeShifts: FloatArray,
    ) {
        val children = ArrayList<SubGrid>()

        /** Whether the point (seconds, longitude positive west) is in the sub-grid, its edges included. */
        fun contains(latitude: Double, westLongitude: Double): Boolean {
            val epsilon = 1e-9 * latitudeStep
            return latitude >= south - epsilon && latitude <= north + epsilon && westLongitude >= east - epsilon && westLongitude <= west + epsilon
        }

        /** The shifts (seconds) at the point (seconds, longitude positive west), interpolated in the cell holding it. */
        fun shift(latitude: Double, westLongitude: Double, result: DoubleArray) {
            var y = (latitude - south) / latitudeStep
            var x = (westLongitude - east) / longitudeStep
            var row = floor(y).toInt().coerceIn(0, maxOf(0, rows - 2))
            var column = floor(x).toInt().coerceIn(0, maxOf(0, columns - 2))
            y = (y - row).coerceIn(0.0, 1.0)
            x = (x - column).coerceIn(0.0, 1.0)
            if (rows == 1) { row = 0; y = 0.0 }
            if (columns == 1) { column = 0; x = 0.0 }
            val n1 = row * columns + column
            val n2 = if (columns > 1) n1 + 1 else n1
            val n3 = if (rows > 1) n1 + columns else n1
            val n4 = if (rows > 1) n2 + columns else n2
            result[0] = bilinear(latitudeShifts, n1, n2, n3, n4, x, y)
            result[1] = bilinear(longitudeShifts, n1, n2, n3, n4, x, y)
        }
    }

    /** The names of the sub-grids, in the order of the file. */
    val subGridNames: List<String> get() = grids.map { it.name }

    private val roots: List<SubGrid> = run {
        val byName = grids.associateBy { it.name }
        val roots = ArrayList<SubGrid>()
        for (g in grids) {
            val parent = byName[g.parent]
            if (parent == null || parent === g) roots += g else parent.children += g
        }
        roots
    }

    /** The finest sub-grid holding the point (seconds, longitude positive west), null if none. */
    private fun gridAt(latitude: Double, westLongitude: Double): SubGrid? {
        var grid = roots.firstOrNull { it.contains(latitude, westLongitude) } ?: return null
        while (true) grid = grid.children.firstOrNull { it.contains(latitude, westLongitude) } ?: return grid
    }

    override fun contains(longitude: Double, latitude: Double): Boolean = gridAt(latitude * 3600, -longitude * 3600) != null

    override fun forward(longitude: Double, latitude: Double, result: DoubleArray): Boolean {
        val lat = latitude * 3600
        val lonW = -longitude * 3600
        val grid = gridAt(lat, lonW) ?: return false
        val shift = DoubleArray(2)
        grid.shift(lat, lonW, shift)
        result[0] = -(lonW + shift[1]) / 3600
        result[1] = (lat + shift[0]) / 3600
        return true
    }

    override fun toString(): String = "NTv2 $from → $to (${grids.size} sub-grids)"

    companion object {
        /** The grid of the bytes of an NTv2 file (.gsb), little- or big-endian. */
        fun parse(bytes: ByteArray): Ntv2Grid {
            require(bytes.size >= 176) { "Not an NTv2 file: ${bytes.size} bytes" }
            val reader = Reader(bytes)
            require(reader.text(0) == "NUM_OREC") { "Not an NTv2 file: it starts with ${reader.text(0)}" }
            reader.littleEndian = reader.int(8) == 11
            if (!reader.littleEndian) require(reader.int(8) == 11) { "Not an NTv2 file: NUM_OREC ${reader.int(8)}" }
            // the records of the overview, then of each sub-grid's header (16 bytes each), and the number of sub-grids
            val overview = reader.int(8)
            val header = reader.int(24)
            val subGrids = reader.int(40)
            val unit = when (reader.text(56).trim().uppercase()) {
                "SECONDS" -> 1.0
                "MINUTES" -> 60.0
                "DEGREES" -> 3600.0
                else -> throw IllegalArgumentException("Unknown unit of the NTv2 grid: ${reader.text(56)}")
            }
            val from = reader.text(88).trim()
            val to = reader.text(104).trim()
            var at = overview * 16
            val grids = ArrayList<SubGrid>(subGrids)
            repeat(subGrids) {
                require(at + header * 16 <= bytes.size) { "The NTv2 file ends within the header of a sub-grid, at byte $at" }
                require(reader.text(at) == "SUB_NAME") { "Not an NTv2 sub-grid at byte $at: ${reader.text(at)}" }
                val name = reader.text(at + 8).trim()
                val parent = reader.text(at + 24).trim()
                val south = reader.double(at + 72) * unit
                val north = reader.double(at + 88) * unit
                val east = reader.double(at + 104) * unit
                val west = reader.double(at + 120) * unit
                val latitudeStep = reader.double(at + 136) * unit
                val longitudeStep = reader.double(at + 152) * unit
                val count = reader.int(at + 168)
                val rows = ((north - south) / latitudeStep).roundToInt() + 1
                val columns = ((west - east) / longitudeStep).roundToInt() + 1
                require(rows * columns == count) { "The sub-grid $name has $count nodes, not $rows × $columns" }
                at += header * 16
                require(at + count * 16 <= bytes.size) { "The NTv2 file ends within the sub-grid $name" }
                val latitudeShifts = FloatArray(count) { reader.float(at + it * 16) * unit.toFloat() }
                val longitudeShifts = FloatArray(count) { reader.float(at + it * 16 + 4) * unit.toFloat() }
                at += count * 16
                grids += SubGrid(name, parent, south, north, east, west, latitudeStep, longitudeStep, rows, columns, latitudeShifts, longitudeShifts)
            }
            return Ntv2Grid(grids, from, to)
        }
    }

    private class Reader(private val bytes: ByteArray) {
        var littleEndian = true

        fun text(at: Int): String = bytes.decodeToString(at, at + 8)

        fun int(at: Int): Int {
            var v = 0
            for (k in 0 until 4) v = v or ((bytes[at + (if (littleEndian) k else 3 - k)].toInt() and 0xFF) shl (8 * k))
            return v
        }

        fun long(at: Int): Long {
            var v = 0L
            for (k in 0 until 8) v = v or ((bytes[at + (if (littleEndian) k else 7 - k)].toLong() and 0xFF) shl (8 * k))
            return v
        }

        fun double(at: Int): Double = Double.fromBits(long(at))
        fun float(at: Int): Float = Float.fromBits(int(at))
    }
}
