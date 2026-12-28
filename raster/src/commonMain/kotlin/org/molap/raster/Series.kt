/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.raster

import org.molap.array.ArraySlice
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.NullMask
import org.molap.dataframe.ObjectColumn
import org.molap.index.IntegerRangeUniqueIndex
import kotlin.reflect.KClass
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/*
 * The operations of rasters over one of their dimensions (series of places from a raster):
 * valuesAtOver and zonalOver, the coordinate of the steps, the time dimension and its cell methods, and the long table
 * of places by steps (a vector data cube of stars, here an ordinary data frame).
 */

/** The most values read at once over a dimension (64 MB of doubles); smaller in the tests, to read by regions and blocks. */
internal var overValues = 8_000_000L

/**
 * Reads the cells of [regions] (rows and columns of the grid) at the [steps] of [dimension], the others at [indices],
 * and hands [use] each step (from 0), region and the values of the cells [at] (row, column): the window holding every
 * region read for as many steps at once as fit in [overValues] values, else the window of each region by itself.
 */
internal suspend fun Raster.readOver(
    dimension: String,
    steps: IntRange,
    indices: Map<String, Int>,
    regions: List<Pair<IntRange, IntRange>>,
    use: (step: Int, region: Int, at: (Int, Int) -> Double) -> Unit,
) {
    require(dimension in others) { "$dimension is not a dimension of ${variable.name} beside its grid ($others)" }
    if (steps.isEmpty() || regions.isEmpty()) return
    val rows = regions.minOf { it.first.first }..regions.maxOf { it.first.last }
    val columns = regions.minOf { it.second.first }..regions.maxOf { it.second.last }
    val cells = rows.count().toLong() * columns.count()
    if (cells <= overValues) {
        read(dimension, steps, indices, rows, columns) { step, at -> for (k in regions.indices) use(step, k, at) }
    } else {
        for ((k, region) in regions.withIndex()) {
            read(dimension, steps, indices, region.first, region.second) { step, at -> use(step, k, at) }
        }
    }
}

/** The window of [rows] and [columns] at the [steps] of [dimension], read by blocks of steps of [overValues] values at most. */
private suspend fun Raster.read(dimension: String, steps: IntRange, indices: Map<String, Int>, rows: IntRange, columns: IntRange, use: (step: Int, at: (Int, Int) -> Double) -> Unit) {
    val width = columns.count()
    val cells = rows.count() * width
    val block = (overValues / cells).coerceIn(1L, steps.count().toLong()).toInt()
    var from = steps.first
    while (from <= steps.last) {
        val to = minOf(steps.last, from + block - 1)
        val values = windowOver(dimension, from..to, indices, rows, columns)
        for (s in from..to) {
            val base = (s - from) * cells
            use(s - steps.first) { r, c -> values[base + (r - rows.first) * width + (c - columns.first)] }
        }
        from = to + 1
    }
}

/**
 * The dimension of the time of this raster: the first of its [Raster.others] whose coordinate holds instants (CF
 * times), null when none does.
 */
val Raster.timeDimension: String?
    get() = others.firstOrNull { dataset.coordinates[it]?.isTime == true }

/**
 * The coordinate of [dimension] at [steps]: its instants (CF times), numbers or texts, else the indices themselves.
 */
suspend fun Raster.coordinateOf(dimension: String, steps: IntRange = 0 until size(dimension)): List<Any?> {
    val coordinate = dataset.coordinates[dimension]?.takeIf { it.dimensions == listOf(dimension) } ?: return steps.toList()
    val selection = listOf(ArraySlice(steps.first, steps.last + 1))
    return when {
        steps.isEmpty() -> emptyList()
        coordinate.isTime -> coordinate.readTimes(selection).toList()
        coordinate.isString -> coordinate.readStrings(selection).toList()
        else -> coordinate.read(selection).toList()
    }
}

/**
 * The method of the variable over [dimension] in its CF `cell_methods` ("time: sum" gives "sum" for the time,
 * "lat: lon: mean" "mean" for both), the dimension named by itself or, for a time, as "time"; null when none is named.
 * How its values add up over that dimension: summed (a precipitation), averaged, a point in time...
 */
fun Raster.cellMethod(dimension: String): String? {
    val methods = variable.attribute("cell_methods") ?: return null
    val isTime = dataset.coordinates[dimension]?.isTime == true
    for (match in CELL_METHOD.findAll(methods)) {
        val names = match.groupValues[1].split(':').map { it.trim() }.filter { it.isNotEmpty() }
        if (dimension in names || (isTime && "time" in names)) return match.groupValues[2]
    }
    return null
}

/** A cell method of CF: names each followed by a colon, then the method. */
private val CELL_METHOD = Regex("((?:[A-Za-z_][\\w-]*\\s*:\\s*)+)([A-Za-z_]\\w*)")

/**
 * A long table of places by steps: a row per place and step, place
 * after place, each with its steps in order. Its columns: the [placeColumns] of [places] at [placeRows] (the same
 * within the rows of a place), [stepName] with the [steps] (instants, numbers or texts), then a column per entry of
 * [values] (per step, a value per place; NaN missing).
 */
fun seriesTable(
    places: DataFrame<Int, String, Any?>,
    placeRows: List<Int>,
    placeColumns: List<String>,
    stepName: String,
    steps: List<Any?>,
    values: Map<String, Array<DoubleArray>>,
): ColumnStoreDataFrame<Int, String> {
    val stepCount = steps.size
    val rows = placeRows.size * stepCount
    val columns = ArrayList<Pair<String, DataColumn<*>>>()
    for (name in placeColumns) {
        val placeValues = placeRows.map { places.getValueAt(it, name) }
        columns += name to repeated(placeValues, places.getColumnClass(name), rows) { row -> row / stepCount }
    }
    columns += stepName to repeated(steps, steps.firstOrNull { it != null }?.let { it::class } ?: Int::class, rows) { row -> row % stepCount }
    for ((name, byStep) in values) {
        require(byStep.size == stepCount && byStep.all { it.size == placeRows.size }) { "$name: ${byStep.size} steps of ${byStep.firstOrNull()?.size} places, $stepCount of ${placeRows.size} expected" }
        val column = DoubleArray(rows) { row -> byStep[row % stepCount][row / stepCount] }
        columns += name to DoubleColumn(column, NullMask.of(rows) { column[it].isNaN() })
    }
    return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, rows - 1), columns)
}

/**
 * A column of [rows] rows, [index] giving the position in [values] of each: integers as integers, the other numbers as
 * doubles, texts and instants coded once, the others as they are.
 */
private fun repeated(values: List<Any?>, type: KClass<*>, rows: Int, index: (Int) -> Int): DataColumn<*> = when {
    values.any { it != null } && values.all { it == null || it is Int } -> {
        val numbers = IntArray(rows) { (values[index(it)] as Int?) ?: 0 }
        IntColumn(numbers, NullMask.of(rows) { values[index(it)] == null })
    }
    values.any { it != null } && values.all { it == null || it is Long } -> {
        val numbers = LongArray(rows) { (values[index(it)] as Long?) ?: 0L }
        LongColumn(numbers, NullMask.of(rows) { values[index(it)] == null })
    }
    values.any { it != null } && values.all { it == null || it is Number } -> {
        val numbers = DoubleArray(rows) { (values[index(it)] as Number?)?.toDouble() ?: Double.NaN }
        DoubleColumn(numbers, NullMask.of(rows) { numbers[it].isNaN() })
    }
    values.all { it == null || it is String } || values.all { it == null || it is Instant } -> {
        val distinct = LinkedHashMap<Any, Int>()
        val codes = IntArray(values.size) { i -> values[i]?.let { v -> distinct.getOrPut(v) { distinct.size } } ?: -1 }
        DictionaryColumn(IntArray(rows) { codes[index(it)] }, distinct.keys.toList(), if (values.any { it is Instant }) Instant::class else String::class)
    }
    else -> ObjectColumn<Any?>(Array(rows) { values[index(it)] }, type)
}
