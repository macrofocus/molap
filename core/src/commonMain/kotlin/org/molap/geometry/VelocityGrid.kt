/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

/**
 * A grid of the velocities of the ground, as PROJ's (GeoTIFF of TYPE VELOCITY: eur_nkg_nkgrf17vel.tif for the uplift of
 * Scandinavia, ca_nrc_NAD83v70VG.tif for Canada, is_lmi_ISN_vel_beta.tif for Iceland), for [CoordinateSystem.withVelocities]:
 * the east, north and up velocities of the points (bands east_velocity, north_velocity and up_velocity, in
 * millimetres a year unless said otherwise), interpolated bilinearly between the nodes of the finest sub-grid holding a
 * point, as PROJ's deformation operation reads them; a grid without its third band moves the points horizontally.
 *
 * @author Luc Girardin
 */
class VelocityGrid private constructor(
    private val grids: List<GeoRaster>,
    /** The metadata of the first image (area_of_use, DESCRIPTION, TYPE…). */
    val metadata: Map<String, String>,
    /** The EPSG code of the geographic CRS of the grid (GeographicTypeGeoKey), null if the file does not say. */
    val geographicCrs: Int?,
    private val vertical: Boolean,
) {
    /** The number of sub-grids. */
    val subGridCount: Int get() = grids.size

    /**
     * The east, north and up velocities (metres a year) at the [longitude] and [latitude] (degrees), in [result];
     * false (and NaN) outside the grid.
     */
    fun velocity(longitude: Double, latitude: Double, result: DoubleArray): Boolean {
        val values = DoubleArray(if (vertical) 3 else 2)
        val inside = GeoRaster.valuesAt(grids, longitude, latitude, values)
        result[0] = values[0]
        result[1] = values[1]
        result[2] = if (vertical) values[2] else if (inside) 0.0 else Double.NaN
        return inside && !values.any { it.isNaN() }
    }

    override fun toString(): String = "Velocity grid ${metadata["DESCRIPTION"] ?: metadata["area_of_use"] ?: ""} (${grids.size} sub-grids)".replace("  ", " ")

    companion object {
        /** The grid of the bytes of a GeoTIFF of PROJ of TYPE VELOCITY. */
        fun parse(bytes: ByteArray): VelocityGrid {
            val types = setOf("VELOCITY")
            val read = try {
                GeoRaster.readGeoTiff(bytes, types, listOf("east_velocity", "north_velocity", "up_velocity"), ::metresAYear)
            } catch (e: IllegalArgumentException) {
                // a grid of horizontal velocities only
                if (e.message?.startsWith("The grid has") != true) throw e
                return GeoRaster.readGeoTiff(bytes, types, listOf("east_velocity", "north_velocity"), ::metresAYear)
                    .let { VelocityGrid(it.rasters, it.metadata, it.geographicCrs, false) }
            }
            return VelocityGrid(read.rasters, read.metadata, read.geographicCrs, true)
        }

        private fun metresAYear(unit: String?): Double? = when (unit?.lowercase()) {
            null, "millimetres per year", "millimeters per year", "mm/year", "mm/yr" -> 0.001
            "metres per year", "meters per year", "m/year", "m/yr" -> 1.0
            else -> null
        }
    }
}
