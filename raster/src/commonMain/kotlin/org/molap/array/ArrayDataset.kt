/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.array

import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.geometry.CoordinateSystem
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.NullMask
import org.molap.index.IntegerRangeUniqueIndex
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * A dataset of N-dimensional variables over named dimensions, as xarray reads one, whatever its format (a group of a
 * Zarr store, later a GeoTIFF or a NetCDF file): the [coordinates] of its dimensions (a 1-D variable named as its
 * dimension), its [auxiliaryCoordinates] (the latitudes and longitudes of a curvilinear grid), its [dataVariables].
 * Any selection of it becomes a data frame of a row per element ([toDataFrame]).
 *
 * What it reads from (a file, a zip) stays open until it is [closed][close]: by whoever opened it, once it is no longer
 * read (the datasets of one file, its groups, closed together).
 *
 * @author Luc Girardin
 */
interface ArrayDataset : AutoCloseable {
    /** Its title, when it has one. */
    val title: String?

    /** Closes what it reads from (nothing to close by default); its variables can no longer be read. */
    override fun close() {}

    /** The dimensions and their sizes, in the order they first appear. */
    val dimensions: Map<String, Int>

    /** The variables, coordinates included. */
    val variables: List<ArrayVariable>

    /** The coordinate of each dimension that has one. */
    val coordinates: Map<String, ArrayVariable>

    /** The coordinates that are not those of a dimension (the latitudes and longitudes of a curvilinear grid). */
    val auxiliaryCoordinates: List<ArrayVariable>

    /** The variables that are not coordinates. */
    val dataVariables: List<ArrayVariable> get() = variables.filter { it.name !in coordinates && it !in auxiliaryCoordinates }

    /** The variable [name], null if there is none. */
    operator fun get(name: String): ArrayVariable? = variables.firstOrNull { it.name == name }

    /**
     * The coordinate system of its projected coordinates (those whose [ArrayVariable.isProjectionX] and
     * [ArrayVariable.isProjectionY]: the x and y of a GeoTIFF in Swiss LV95), null when it has none (its grids, if any,
     * of latitudes and longitudes).
     */
    val crs: CoordinateSystem? get() = null

    /**
     * Coarser copies of the dataset, finest first (the overviews of a GeoTIFF, the levels of a multiscale Zarr): the same
     * variables over fewer cells, read rather than this one when a coarser grid will do. Empty when it has none.
     */
    val levels: List<ArrayDataset> get() = emptyList()

    /**
     * The dimensions best read as columns ([toDataFrame]'s spread: the bands of a GeoTIFF, a column per band), empty
     * for none.
     */
    val defaultSpread: List<String> get() = emptyList()

    /** The number of rows of [toDataFrame] for these [variables], [slices] and dimensions [spread] into columns. */
    fun rowCount(variables: List<String>, slices: Map<String, ArraySlice> = emptyMap(), spread: List<String> = emptyList()): Long =
        dimensionsOf(variables).filter { it !in spread }.fold(1L) { n, d -> n * (slices[d] ?: ArraySlice.all(dimensions[d]!!)).count }

    /** The dimensions of [variables], in the order they appear. */
    fun dimensionsOf(variables: List<String>): List<String> =
        variables.flatMap { get(it)?.dimensions ?: throw IllegalArgumentException("No variable $it") }.distinct()

    /**
     * The [variables] (all the [dataVariables] of the most dimensions when null) over [slices] of their dimensions as a
     * data frame of one row per element of the grid: a column per dimension (its coordinate: numbers, instants or
     * strings; its index without one), a column per auxiliary coordinate on those dimensions, and a column per variable
     * (decoded numbers, missing ones as nulls; instants; strings). A variable with fewer dimensions is repeated along
     * the others.
     *
     * The dimensions [spread] become columns rather than rows: a column per variable and index of theirs (of their
     * slice), named after the variable and the coordinate there ("t2m 850", "bands red"): the bands of a GeoTIFF or
     * the levels of a model side by side, as variables.
     */
    suspend fun toDataFrame(
        variables: List<String>? = null,
        slices: Map<String, ArraySlice> = emptyMap(),
        maxRows: Int = 50_000_000,
        longitudesFrom180: Boolean = true,
        spread: List<String> = emptyList(),
    ): ColumnStoreDataFrame<Int, String> {
        val chosen = variables ?: defaultVariables()
        val spreadDims = dimensionsOf(chosen).filter { it in spread }
        val dims = dimensionsOf(chosen).filter { it !in spreadDims }
        val counts = dims.map { (slices[it] ?: ArraySlice.all(dimensions[it]!!)).count }
        val total = counts.fold(1L) { a, b -> a * b }
        require(total <= maxRows) { "$total rows: select fewer elements (at most $maxRows)" }
        val rows = total.toInt()
        val strides = cStrides(counts.toIntArray())
        val columns = mutableListOf<Pair<String, DataColumn<*>>>()

        // The position along a dimension of each row
        fun along(dim: Int): (Int) -> Int = { row -> (row / strides[dim]) % counts[dim] }

        /** Each row's index into the values read over the dimensions [own] (a subset of dims, in their order). */
        fun addresses(own: List<String>): IntArray {
            val ownCounts = own.map { counts[dims.indexOf(it)] }.toIntArray()
            val ownStrides = cStrides(ownCounts)
            val positions = own.map { along(dims.indexOf(it)) }
            return IntArray(rows) { row -> var a = 0; for (k in own.indices) a += positions[k](row) * ownStrides[k]; a }
        }

        suspend fun column(variable: ArrayVariable, fixed: Map<String, ArraySlice> = slices): DataColumn<*> {
            val selection = variable.selection(fixed)
            // The dimensions spread have one index each: the values read are over the others
            val own = variable.dimensions.filter { it !in spreadDims }
            val at = addresses(own)
            return when {
                variable.isTime -> dictionary(variable.readTimes(selection), at, Instant::class)
                variable.isString -> dictionary(variable.readStrings(selection), at, String::class)
                else -> {
                    val values = variable.read(selection)
                    // Longitudes of 0..360 as the maps place them, from -180 to 180
                    if (longitudesFrom180 && variable.isLongitude && values.any { it >= 180.0 }) {
                        for (i in values.indices) if (values[i] >= 180.0 && values[i] <= 360.0) values[i] -= 360.0
                    }
                    val expanded = if (own == dims) values else DoubleArray(rows) { values[at[it]] }
                    DoubleColumn(expanded, NullMask.of(rows) { expanded[it].isNaN() })
                }
            }
        }

        for ((k, dim) in dims.withIndex()) {
            val coordinate = coordinates[dim]
            columns += dim to if (coordinate != null) column(coordinate) else {
                val slice = slices[dim] ?: ArraySlice.all(dimensions[dim]!!)
                val position = along(k)
                IntColumn(IntArray(rows) { slice[position(it)] })
            }
        }
        for (aux in auxiliaryCoordinates) {
            if (aux.name !in chosen && dims.containsAll(aux.dimensions)) columns += aux.name to column(aux)
        }
        // The labels of the indices of the dimensions spread, read once
        val labels = spreadDims.associateWith { d -> coordinateLabels(d, slices[d] ?: ArraySlice.all(dimensions[d]!!)) }
        for (name in chosen) {
            if (columns.any { it.first == name }) continue
            val variable = get(name)!!
            val its = spreadDims.filter { it in variable.dimensions }
            if (its.isEmpty()) {
                columns += name to column(variable)
                continue
            }
            // A column per combination of the indices of its dimensions spread, the last varying fastest
            val spreadCounts = its.map { labels.getValue(it).size }
            val combinations = spreadCounts.fold(1) { a, b -> a * b }
            val spreadStrides = cStrides(spreadCounts.toIntArray())
            for (c in 0 until combinations) {
                val positions = its.indices.map { k -> (c / spreadStrides[k]) % spreadCounts[k] }
                val fixed = slices + its.mapIndexed { k, d -> d to ArraySlice.index((slices[d] ?: ArraySlice.all(dimensions[d]!!))[positions[k]]) }
                val title = (listOf(name) + its.mapIndexed { k, d -> labels.getValue(d)[positions[k]] }).joinToString(" ")
                columns += title to column(variable, fixed)
            }
        }
        return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, rows - 1), columns)
    }

    /** The labels of the indices of [slice] of [dimension]: its coordinate there (a number, a text, an instant), else the index. */
    suspend fun coordinateLabels(dimension: String, slice: ArraySlice): List<String> {
        val c = coordinates[dimension] ?: return List(slice.count) { "${slice[it]}" }
        val selection = listOf(slice)
        return when {
            c.isTime -> c.readTimes(selection).map { it?.toString() ?: "" }
            c.isString -> c.readStrings(selection).map { it ?: "" }
            else -> c.read(selection).map { v -> if (v.isFinite() && v == kotlin.math.floor(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString() }
        }
    }

    /** The data variables of the most dimensions (those of the same dimensions as the first of them). */
    fun defaultVariables(): List<String> {
        val most = dataVariables.maxOfOrNull { it.dimensions.size } ?: return emptyList()
        val dims = dataVariables.first { it.dimensions.size == most }.dimensions
        return dataVariables.filter { it.dimensions == dims }.map { it.name }
    }
}

private fun <T : Any> dictionary(values: Array<T?>, at: IntArray, type: kotlin.reflect.KClass<*>): DictionaryColumn<T> {
    val distinct = LinkedHashMap<T, Int>()
    val codes = IntArray(values.size) { i -> values[i]?.let { v -> distinct.getOrPut(v) { distinct.size } } ?: -1 }
    return DictionaryColumn(IntArray(at.size) { codes[at[it]] }, distinct.keys.toList(), type)
}

/** Closes each of [datasets] (and what they read from) once, whatever fails. */
fun closeAll(datasets: Iterable<ArrayDataset>) {
    for (dataset in datasets.distinct()) {
        val _ = runCatching { dataset.close() }
    }
}
