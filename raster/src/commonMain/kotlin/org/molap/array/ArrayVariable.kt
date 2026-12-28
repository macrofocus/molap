/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.array

import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * A variable of an [ArrayDataset], whatever its format (a Zarr array, later the bands of a GeoTIFF or a variable of
 * NetCDF): an N-dimensional array over named [dimensions], its values decoded as xarray reads them with the
 * conventions of CF (fill values as NaN, scale and offset applied, times as instants).
 *
 * @author Luc Girardin
 */
interface ArrayVariable {
    /** The name of the variable. */
    val name: String

    /** The names of its dimensions, in the order of its axes. */
    val dimensions: List<String>

    /** The size of each dimension. */
    val shape: IntArray

    /** The size of each dimension of a chunk (a tile, a block): what is read and decoded at once. */
    val chunkShape: IntArray

    /** The attribute [name] as text (units, long_name, standard_name, calendar...), null when it has none. */
    fun attribute(name: String): String?

    /** The units of the values, from the attribute `units`. */
    val units: String? get() = attribute("units")
    /** The name for people to read, from the attribute `long_name`. */
    val longName: String? get() = attribute("long_name")
    /** The name in the CF conventions, from the attribute `standard_name`. */
    val standardName: String? get() = attribute("standard_name")

    /** Whether it holds instants (CF units "days since ...", or a type of dates). */
    val isTime: Boolean

    /** Whether it holds texts. */
    val isString: Boolean

    /** Whether the values are numbers, neither times nor texts. */
    val isNumeric: Boolean get() = !isTime && !isString

    /** Whether it holds latitudes: by its standard name, its units (degrees_north) or its name (lat, latitude). */
    val isLatitude: Boolean get() = standardName == "latitude" ||
        units?.lowercase()?.replace(" ", "")?.let { it in setOf("degrees_north", "degree_north", "degrees_n", "degree_n", "degreesn", "degreen") } == true ||
        name.lowercase() in setOf("lat", "latitude", "nav_lat")

    /** Whether it holds longitudes: by its standard name, its units (degrees_east) or its name (lon, longitude). */
    val isLongitude: Boolean get() = standardName == "longitude" ||
        units?.lowercase()?.replace(" ", "")?.let { it in setOf("degrees_east", "degree_east", "degrees_e", "degree_e", "degreese", "degreee") } == true ||
        name.lowercase() in setOf("lon", "longitude", "long", "nav_lon")

    /**
     * Whether it holds the x of projected coordinates (in [ArrayDataset.crs]): by its standard name
     * (projection_x_coordinate), else its axis (X) when it is not a longitude.
     */
    val isProjectionX: Boolean get() = standardName == "projection_x_coordinate" || (attribute("axis")?.uppercase() == "X" && !isLongitude)

    /** Whether it holds the y of projected coordinates: projection_y_coordinate, else the axis Y when not a latitude. */
    val isProjectionY: Boolean get() = standardName == "projection_y_coordinate" || (attribute("axis")?.uppercase() == "Y" && !isLatitude)

    /** Its name with its long name and units when it has them, "t2m: 2 metre temperature (degC)". */
    val label: String get() = buildString {
        append(name)
        longName?.let { append(": ").append(it) }
        units?.takeIf { !isTime }?.let { append(" (").append(it).append(')') }
    }

    /** The slices of [slices] (by dimension name; all of a dimension not named), in the order of its dimensions. */
    fun selection(slices: Map<String, ArraySlice>): List<ArraySlice> =
        dimensions.mapIndexed { k, d -> slices[d] ?: ArraySlice.all(shape[k]) }

    /** The numbers of [selection] (all when null) in C order, decoded: missing values as NaN, scaled and offset. */
    suspend fun read(selection: List<ArraySlice>? = null): DoubleArray

    /** The instants of a time ([isTime]), null where missing. */
    suspend fun readTimes(selection: List<ArraySlice>? = null): Array<Instant?>

    /** The texts of [selection]. */
    suspend fun readStrings(selection: List<ArraySlice>? = null): Array<String?>
}
