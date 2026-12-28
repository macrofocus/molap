/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.atanh
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh
import org.molap.platform.sharedLazy

/**
 * A coordinate system, from its well-known text (the WKT of ESRI and of the OGC, version 1, as in a .prj file) or its
 * EPSG code ([of], [epsg]): what its coordinates are, how they become longitudes and latitudes of WGS84 ([toWgs84])
 * and back ([fromWgs84]), and so how they become those of another system ([transform]), as PROJ's (and GeoPandas')
 * `to_crs`.
 *
 * Not a port of PROJ: the projections most met (transverse Mercator, as UTM, the British National Grid and
 * Gauss-Krüger; the Lambert conformal conic, as Lambert-93 and the State Planes; Mercator and the Web Mercator of the
 * tiles; Albers; the Lambert azimuthal equal-area of Europe; the oblique stereographic of the Netherlands; the Swiss
 * oblique Mercator; Equal Earth, of maps of the world), forward and inverse, on any ellipsoid, in meters or feet,
 * with the shift of the datum to WGS84 (seven parameters, the position vector) from the TOWGS84 of the text or, for
 * the datums of these grids, from a table
 * (within a few meters) or, given one ([withGrid]), from a grid of shifts in the NTv2 format (within a few
 * centimeters, as PROJ with the same grid). In two dimensions, as PROJ: the points are taken on the ellipsoid
 * of their datum, so that a round trip through another datum comes back within a few millimeters (the heights it
 * would take left out). Heights: above the ellipsoid, or above a geoid ([withGeoid]: EGM96, chgeo2004…, the grids of
 * heights of PROJ, GeoTIFF or GTX), converted by the three-dimensional [toWgs84], [fromWgs84] and [transform] as PROJ
 * converts them. Epochs: coordinates moving with the ground ([withVelocities], [atEpoch]: NKG_RF17vel, NAD83v70VG…,
 * PROJ's velocity grids), moved between epochs as PROJ's deformation operation moves them, or displaced by a
 * deformation model ([withDeformationModel]: the NZGD2000 model, as PROJ's defmodel). For the others,
 * [isSupported] is false and the coordinates are to be left as they are.
 *
 * @author Luc Girardin
 */
class CoordinateSystem private constructor(
    /** The name of the coordinate system, as its text gives it. */
    val name: String,
    private val ellipsoid: Ellipsoid,
    /** The longitude of the prime meridian, in radians east of Greenwich. */
    private val primeMeridian: Double,
    /** The radians of a unit of the geographic coordinates. */
    private val angularUnit: Double,
    /** The translations (m), rotations (rad) and scale (1 + s) to WGS84, null for none. */
    private val shift: DoubleArray?,
    private val projection: Projection?,
    /** The meters of a unit of the projected coordinates. */
    private val linearUnit: Double,
    /** Why the coordinates cannot be converted, null when they can. */
    val unsupported: String?,
    /**
     * The grid of shifts of the datum to WGS84 (as PROJ's `+nadgrids`), taken where it covers the points, the
     * seven-parameter shift elsewhere; null for none ([withGrid]).
     */
    val grid: DatumGrid? = null,
    /**
     * The grids of the heights of this system ([withGeoid]): its heights are above the geoid they give (h = H + N),
     * empty for heights above the ellipsoid.
     */
    val geoids: List<VerticalGrid> = emptyList(),
    /** The velocities of the ground ([withVelocities]), null for none. */
    val velocities: VelocityGrid? = null,
    /** The epoch (decimal year) of the coordinates the conversions to and from WGS84 are of ([withVelocities]). */
    val referenceEpoch: Double = Double.NaN,
    /** The epoch (decimal year) of the coordinates of this system ([atEpoch]), NaN for its [referenceEpoch]. */
    val epoch: Double = Double.NaN,
    /** The deformation model between this system and WGS84 ([withDeformationModel]), null for none. */
    val deformation: DeformationModel? = null,
    /** Whether this system is the target of the [deformation] model (WGS84 its source) rather than its source. */
    private val deformationReversed: Boolean = false,
) {
    /** Whether [toWgs84] converts the coordinates of this system. */
    val isSupported: Boolean get() = unsupported == null

    /** Whether the coordinates are longitudes and latitudes (not projected). */
    val isGeographic: Boolean get() = projection == null

    /** Whether the coordinates already are the longitudes and latitudes of WGS84, in degrees (or as good as). */
    val isWgs84: Boolean
        get() = isSupported && projection == null && shift == null && grid == null && geoids.isEmpty() && velocities == null && deformation == null && primeMeridian == 0.0 && abs(angularUnit - PI / 180) < 1e-12

    /**
     * This system with its datum shifted to WGS84 by the [grid] (NTv2 or GeoTIFF, from its datum to WGS84 or to a datum as good as,
     * as ETRS89 or NAD83) where it covers the points, by the seven parameters of its text elsewhere, as PROJ with an
     * optional grid (`+nadgrids=@grid.gsb`): CHENyx06 for the Swiss LV03 and LV95, OSTN15 for the British National Grid,
     * BETA2007 for the Gauss-Krüger zones of Germany, ntf_r93 for the NTF of France, NTv2_0 for the NAD27 of Canada.
     */
    fun withGrid(grid: DatumGrid): CoordinateSystem =
        copy(grid = grid)

    private fun copy(
        grid: DatumGrid? = this.grid,
        geoids: List<VerticalGrid> = this.geoids,
        velocities: VelocityGrid? = this.velocities,
        referenceEpoch: Double = this.referenceEpoch,
        epoch: Double = this.epoch,
        deformation: DeformationModel? = this.deformation,
        deformationReversed: Boolean = this.deformationReversed,
    ) = CoordinateSystem(
        name, ellipsoid, primeMeridian, angularUnit, shift, projection, linearUnit, unsupported, grid, geoids, velocities, referenceEpoch, epoch,
        deformation, deformationReversed,
    )

    /**
     * This system as the source CRS of the deformation [model] (as NZGD2000 of the NZGD2000 deformation model), WGS84
     * standing for its target CRS (as ITRF96, within a few centimetres) at the epoch of the coordinates of WGS84 that
     * [atEpoch] gives: [toWgs84] displaces the coordinates by the model at that epoch, [fromWgs84] takes the
     * displacement off (by iteration), as PROJ's defmodel; the system the [model]'s target if [reverse]. Without an
     * epoch, no displacement.
     */
    fun withDeformationModel(model: DeformationModel, reverse: Boolean = false): CoordinateSystem =
        copy(deformation = model, deformationReversed = reverse)

    /**
     * The uncertainty of the displacement of the deformation model at the coordinates [x]/[y] of this system at its
     * epoch ([atEpoch]), horizontal (circular 95%) and vertical (95%) in metres ([DeformationModel.uncertainty]); NaN
     * without a model or an epoch, or where the model is not.
     */
    fun deformationUncertainty(x: Double, y: Double, result: DoubleArray = DoubleArray(2)): DoubleArray {
        val model = deformation
        if (model == null || epoch.isNaN() || !isSupported) {
            result[0] = Double.NaN; result[1] = Double.NaN
            return result
        }
        val p = DoubleArray(2)
        toGeodetic(x, y, p)
        model.uncertainty(p[0] * 180 / PI, p[1] * 180 / PI, epoch, result)
        return result
    }

    /** The point in [p] (radians, with the prime meridian) at the [height] displaced by the deformation model at the epoch, towards WGS84 if [toWgs84]; its height returned. */
    private fun deform(p: DoubleArray, height: Double, toWgs84: Boolean): Double {
        val model = deformation ?: return height
        if (epoch.isNaN()) return height
        val out = DoubleArray(3)
        val longitude = p[0] * 180 / PI
        val latitude = p[1] * 180 / PI
        if (toWgs84 != deformationReversed) model.forward(longitude, latitude, height, epoch, ellipsoid.a, ellipsoid.e2, out)
        else model.inverse(longitude, latitude, height, epoch, ellipsoid.a, ellipsoid.e2, out)
        p[0] = out[0] * PI / 180
        p[1] = out[1] * PI / 180
        return out[2]
    }

    /**
     * This system with its coordinates moving with the ground by the [velocities], as PROJ's deformation operation:
     * its datum shifted to WGS84 (and back) at the [referenceEpoch] (decimal year), and its coordinates of an [epoch]
     * ([atEpoch]) moved there first by the velocities times the years between (east, north and up, through geocentric
     * coordinates on its ellipsoid; the points outside the grid NaN). So that `system.atEpoch(2010.0).transform(x, y,
     * z, system.atEpoch(2025.0))` moves a point by 15 years of motion, and a data frame by [org.molap.dataframe.toCrs].
     */
    fun withVelocities(velocities: VelocityGrid, referenceEpoch: Double): CoordinateSystem {
        require(!referenceEpoch.isNaN()) { "A reference epoch is a year" }
        return copy(velocities = velocities, referenceEpoch = referenceEpoch)
    }

    /** This system with coordinates of the [epoch] (decimal year): moved to and from its reference epoch by its velocities. */
    fun atEpoch(epoch: Double): CoordinateSystem = copy(epoch = epoch)

    /**
     * The geodetic point in [p] (radians, with the prime meridian) at the [height] above the ellipsoid moved by the
     * velocities over the [years] (as PROJ's deformation: the displacements east, north and up added to its geocentric
     * coordinates), its height returned; NaN outside the grid of the velocities.
     */
    private fun displace(p: DoubleArray, height: Double, years: Double): Double {
        val grid = velocities ?: return height
        if (years.isNaN() || years == 0.0) return height
        val longitude = p[0]
        val latitude = p[1]
        val v = DoubleArray(3)
        if (!grid.velocity(longitude * 180 / PI, latitude * 180 / PI, v)) {
            p[0] = Double.NaN; p[1] = Double.NaN
            return Double.NaN
        }
        val east = v[0] * years
        val north = v[1] * years
        val up = v[2] * years
        val e = ellipsoid
        val sinPhi = sin(latitude); val cosPhi = cos(latitude)
        val sinLambda = sin(longitude); val cosLambda = cos(longitude)
        val nu = e.a / sqrt(1 - e.e2 * sinPhi * sinPhi)
        val x = (nu + height) * cosPhi * cosLambda - sinLambda * east - sinPhi * cosLambda * north + cosPhi * cosLambda * up
        val y = (nu + height) * cosPhi * sinLambda + cosLambda * east - sinPhi * sinLambda * north + cosPhi * sinLambda * up
        val z = (nu * (1 - e.e2) + height) * sinPhi + cosPhi * north + sinPhi * up
        val r = sqrt(x * x + y * y)
        val phi = geodeticLatitude(r, z, e.a, e.e2)
        p[0] = atan2(y, x)
        p[1] = phi
        return r * cos(phi) + z * sin(phi) - e.a * sqrt(1 - e.e2 * sin(phi) * sin(phi))
    }

    /**
     * This system with heights above a geoid rather than the ellipsoid, as a compound system of PROJ (as EPSG:2056+5728,
     * or `+geoidgrids=`): the height of the geoid N is that of the [grids] of [VerticalGrid.Kind.GEOID] (chgeo2004 for
     * LN02 and LHN95, EGM96 or EGM2008 for heights above the mean sea, GEOID18 for NAVD88…) less that of the grids of
     * [VerticalGrid.Kind.OFFSET] (from those heights to others), taken at the longitude and latitude of this system's
     * datum, and the ellipsoidal height h = H + N. Only the 3D conversions ([toWgs84], [fromWgs84] and [transform] with
     * heights) read them.
     */
    fun withGeoid(vararg grids: VerticalGrid): CoordinateSystem =
        copy(geoids = grids.toList())

    /**
     * Whether the [geoid] is read at the longitudes and latitudes of WGS84 (its CRS WGS 84 or a datum as good as: ETRS89,
     * NAD83…) rather than at those of this system's datum, which is shifted.
     */
    private fun onWgs84(geoid: VerticalGrid): Boolean = (shift != null || grid != null) && geoid.geographicCrs in WGS84_LIKE

    /** The height of the [geoids] that [onWgs84] says ([wgs84]) or not at the [longitude] and [latitude] (degrees). */
    private fun undulation(longitude: Double, latitude: Double, wgs84: Boolean): Double {
        var n = 0.0
        for (g in geoids) if (onWgs84(g) == wgs84) n += if (g.kind == VerticalGrid.Kind.GEOID) g.value(longitude, latitude) else -g.value(longitude, latitude)
        return n
    }

    /**
     * The height N (metres) of the geoid of this system above the ellipsoid at the [longitude] and [latitude] (degrees,
     * of the CRS of its grids): 0 without a geoid, NaN outside its grids.
     */
    fun undulation(longitude: Double, latitude: Double): Double = undulation(longitude, latitude, false) + undulation(longitude, latitude, true)

    /**
     * The longitude and latitude of WGS84 (degrees) and the height above its ellipsoid (metres) of the coordinates
     * [x]/[y] and the height [z] of this system (above its ellipsoid, or above its geoid [withGeoid]), as PROJ: the
     * position shifted with the datum at the height as it is (the seven parameters move the position only, the height
     * carried through), then the height of the geoid added, read at the longitude and latitude of its grid's datum (this
     * system's, or WGS84's for a grid on WGS 84, ETRS89, NAD83…). NaN outside the grids of the geoid.
     */
    fun toWgs84(x: Double, y: Double, z: Double, result: DoubleArray = DoubleArray(3)): DoubleArray {
        if (!isSupported) {
            result[0] = x; result[1] = y; result[2] = z
            return result
        }
        var n = 0.0
        if (geoids.isNotEmpty()) {
            val own = DoubleArray(2)
            toGeodetic(x, y, own)
            n = undulation(own[0] * 180 / PI, own[1] * 180 / PI, false)
        }
        val moved = toWgs84At(x, y, z, result)
        result[2] = if (geoids.isEmpty()) moved else moved + n + undulation(result[0], result[1], true)
        return result
    }

    /**
     * The coordinates and height in this system (above its ellipsoid, or its geoid) of the [longitude], [latitude]
     * (degrees) and [height] above the ellipsoid of WGS84: the inverse of [toWgs84] (the height of the geoid taken off
     * first, the position then shifted at the height that is left).
     */
    fun fromWgs84(longitude: Double, latitude: Double, height: Double, result: DoubleArray = DoubleArray(3)): DoubleArray {
        if (!isSupported) {
            result[0] = longitude; result[1] = latitude; result[2] = height
            return result
        }
        if (geoids.isEmpty()) {
            result[2] = fromWgs84At(longitude, latitude, height, result)
            return result
        }
        var z = height - undulation(longitude, latitude, true)
        val own = DoubleArray(2)
        // the geoid on this datum read where the point is, then the position shifted again at the height found
        repeat(2) {
            fromWgs84At(longitude, latitude, z, result)
            toGeodetic(result[0], result[1], own)
            z = height - undulation(longitude, latitude, true) - undulation(own[0] * 180 / PI, own[1] * 180 / PI, false)
        }
        result[2] = fromWgs84At(longitude, latitude, z, result)
        return result
    }

    /** The coordinates and height in the system [to] of the coordinates [x]/[y] and height [z] of this one, through WGS84. */
    fun transform(x: Double, y: Double, z: Double, to: CoordinateSystem, result: DoubleArray = DoubleArray(3)): DoubleArray {
        require(isSupported) { "The coordinates of $name cannot be converted: $unsupported" }
        require(to.isSupported) { "The coordinates of ${to.name} cannot be converted: ${to.unsupported}" }
        if (to === this) {
            result[0] = x; result[1] = y; result[2] = z
            return result
        }
        toWgs84(x, y, z, result)
        return to.fromWgs84(result[0], result[1], result[2], result)
    }

    /**
     * The longitude and latitude of WGS84, in degrees, of the coordinates [x]/[y] of this system (as they are when it
     * is not supported).
     */
    fun toWgs84(x: Double, y: Double, result: DoubleArray = DoubleArray(2)): DoubleArray = result.also { toWgs84At(x, y, 0.0, it) }

    /**
     * [toWgs84], the point at the [height] above the ellipsoid moved to the reference epoch by the velocities, and
     * shifted by the seven parameters at its height (as PROJ, its position only); its height after its moves returned.
     */
    private fun toWgs84At(x: Double, y: Double, height: Double, result: DoubleArray): Double {
        if (!isSupported) {
            result[0] = x; result[1] = y
            return height
        }
        toGeodetic(x, y, result)
        val moved = deform(result, displace(result, height, referenceEpoch - epoch), true)
        result[0] = result[0] * 180 / PI
        result[1] = result[1] * 180 / PI
        if (grid == null || !grid.forward(result[0], result[1], result)) {
            if (shift != null) {
                result[0] = result[0] * PI / 180
                result[1] = result[1] * PI / 180
                shiftDatum(result, ellipsoid, WGS84, moved) { gx, gy, gz, out -> toWgs84Geocentric(gx, gy, gz, out) }
                result[0] = result[0] * 180 / PI
                result[1] = result[1] * 180 / PI
            }
        }
        // Longitudes within a turn: a prime meridian or a shift may take them just beyond
        if (result[0] > 180) result[0] -= 360 else if (result[0] < -180) result[0] += 360
        return moved
    }

    /**
     * The coordinates in this system of the [longitude] and [latitude] of WGS84, in degrees (as they are when it is
     * not supported).
     */
    fun fromWgs84(longitude: Double, latitude: Double, result: DoubleArray = DoubleArray(2)): DoubleArray = result.also { fromWgs84At(longitude, latitude, 0.0, it) }

    /**
     * [fromWgs84], the seven parameters shifting the point at the [height] above the ellipsoid of WGS84 (its position
     * only), then the velocities moving it from the reference epoch to this system's; its height after its moves
     * returned.
     */
    private fun fromWgs84At(longitude: Double, latitude: Double, height: Double, result: DoubleArray): Double {
        if (!isSupported) {
            result[0] = longitude; result[1] = latitude
            return height
        }
        if (grid != null && grid.inverse(longitude, latitude, result)) {
            result[0] = result[0] * PI / 180
            result[1] = result[1] * PI / 180
        } else {
            result[0] = longitude * PI / 180
            result[1] = latitude * PI / 180
            if (shift != null) shiftDatum(result, WGS84, ellipsoid, height) { gx, gy, gz, out -> fromWgs84Geocentric(gx, gy, gz, out) }
        }
        val moved = displace(result, deform(result, height, false), epoch - referenceEpoch)
        fromGeodetic(result[0], result[1], result)
        return moved
    }

    /**
     * The coordinates in the system [to] of the coordinates [x]/[y] of this one, through WGS84 (directly when both
     * have the same datum).
     */
    fun transform(x: Double, y: Double, to: CoordinateSystem, result: DoubleArray = DoubleArray(2)): DoubleArray {
        require(isSupported) { "The coordinates of $name cannot be converted: $unsupported" }
        require(to.isSupported) { "The coordinates of ${to.name} cannot be converted: ${to.unsupported}" }
        if (to === this) {
            result[0] = x; result[1] = y
            return result
        }
        if (sameDatum(to)) {
            toGeodetic(x, y, result)
            return to.fromGeodetic(result[0], result[1], result)
        }
        toWgs84(x, y, result)
        return to.fromWgs84(result[0], result[1], result)
    }

    /** Whether the geodetic coordinates of this system and of [other] are the same (same ellipsoid and shift). */
    private fun sameDatum(other: CoordinateSystem): Boolean =
        velocities == null && other.velocities == null && deformation == null && other.deformation == null && grid === other.grid && ellipsoid.a == other.ellipsoid.a && ellipsoid.e2 == other.ellipsoid.e2 &&
            (shift?.toList() ?: emptyList<Double>()) == (other.shift?.toList() ?: emptyList<Double>())

    /** The longitude (with the prime meridian) and latitude on the ellipsoid, in radians, of the coordinates [x]/[y]. */
    private fun toGeodetic(x: Double, y: Double, result: DoubleArray) {
        if (projection != null) projection.inverse(x * linearUnit, y * linearUnit, result)
        else {
            result[0] = x * angularUnit; result[1] = y * angularUnit
        }
        result[0] += primeMeridian
    }

    /** The coordinates of the [longitude] (with the prime meridian) and [latitude] on the ellipsoid, in radians. */
    private fun fromGeodetic(longitude: Double, latitude: Double, result: DoubleArray): DoubleArray {
        val lambda = turn(longitude - primeMeridian)
        if (projection != null) {
            projection.forward(lambda, latitude, result)
            result[0] /= linearUnit; result[1] /= linearUnit
        } else {
            result[0] = lambda / angularUnit; result[1] = latitude / angularUnit
        }
        return result
    }

    /** The geocentric coordinates shifted from this datum to WGS84 (position vector). */
    private fun toWgs84Geocentric(px: Double, py: Double, pz: Double, out: DoubleArray) {
        val s = shift!!
        out[0] = s[0] + s[6] * (px - s[5] * py + s[4] * pz)
        out[1] = s[1] + s[6] * (s[5] * px + py - s[3] * pz)
        out[2] = s[2] + s[6] * (-s[4] * px + s[3] * py + pz)
    }

    /** The geocentric coordinates shifted from WGS84 to this datum: the inverse of [toWgs84Geocentric]. */
    private fun fromWgs84Geocentric(gx: Double, gy: Double, gz: Double, out: DoubleArray) {
        val s = shift!!
        val dx = (gx - s[0]) / s[6]
        val dy = (gy - s[1]) / s[6]
        val dz = (gz - s[2]) / s[6]
        // the rotation inverted exactly (I + R, R skew-symmetric): (I + R)⁻¹ = (I + rrᵀ - R) / (1 + |r|²)
        val rx = s[3]; val ry = s[4]; val rz = s[5]
        val n = 1 + rx * rx + ry * ry + rz * rz
        out[0] = ((1 + rx * rx) * dx + (rx * ry + rz) * dy + (rx * rz - ry) * dz) / n
        out[1] = ((rx * ry - rz) * dx + (1 + ry * ry) * dy + (ry * rz + rx) * dz) / n
        out[2] = ((rx * rz + ry) * dx + (ry * rz - rx) * dy + (1 + rz * rz) * dz) / n
    }

    /**
     * The geodetic coordinates in [result] (radians) on [from], at the [height] above it, shifted by [move]
     * (geocentric), back on [to] (the position only, as PROJ's pipelines between two-dimensional systems).
     */
    private inline fun shiftDatum(result: DoubleArray, from: Ellipsoid, to: Ellipsoid, height: Double, move: (Double, Double, Double, DoubleArray) -> Unit) {
        val longitude = result[0]
        val latitude = result[1]
        val sinPhi = sin(latitude)
        val cosPhi = cos(latitude)
        val nu = from.a / sqrt(1 - from.e2 * sinPhi * sinPhi)
        val geocentric = DoubleArray(3)
        move((nu + height) * cosPhi * cos(longitude), (nu + height) * cosPhi * sin(longitude), (nu * (1 - from.e2) + height) * sinPhi, geocentric)
        val (gx, gy, gz) = geocentric
        val p = sqrt(gx * gx + gy * gy)
        result[0] = atan2(gy, gx)
        result[1] = geodeticLatitude(p, gz, to.a, to.e2)
    }

    override fun toString(): String = name

    /** An ellipsoid: its semi-major axis in meters and the square of its eccentricity. */
    private class Ellipsoid(val a: Double, val e2: Double) {
        val e = sqrt(e2)

        /** The conformal function t of Snyder (15-9): tan(π/4 - φ/2) / ((1 - e sin φ) / (1 + e sin φ))^(e/2). */
        fun t(phi: Double): Double {
            val es = e * sin(phi)
            // Not below zero at the pole, where the rounding of 90° may take it
            return tan(PI / 4 - phi / 2).coerceAtLeast(0.0) / ((1 - es) / (1 + es)).pow(e / 2)
        }

        /** m of Snyder (14-15): the radius of the parallel over a. */
        fun m(phi: Double): Double = cos(phi) / sqrt(1 - e2 * sin(phi) * sin(phi))

        /** q of Snyder (3-12), of the authalic latitude. */
        fun q(phi: Double): Double {
            val s = sin(phi)
            if (e < 1e-9) return 2 * s
            return (1 - e2) * (s / (1 - e2 * s * s) - ln((1 - e * s) / (1 + e * s)) / (2 * e))
        }

        /**
         * The latitude of the isometric latitude [psi] (ψ = atanh(sin φ) − e atanh(e sin φ)), by Newton's method on
         * s = sin φ (dψ/ds = (1 − e²) / ((1 − s²)(1 − e² s²))), from s = tanh ψ: a few steps of two logarithms each.
         */
        fun latitudeOfIsometric(psi: Double): Double {
            var s = tanh(psi)
            if (e < 1e-9 || abs(s) == 1.0) return asin(s)
            for (iteration in 0 until 12) {
                val es = e * s
                val f = 0.5 * (ln((1 + s) / (1 - s)) - e * ln((1 + es) / (1 - es))) - psi
                val step = f * (1 - s * s) * (1 - es * es) / (1 - e2)
                s = (s - step).coerceIn(-1.0, 1.0)
                if (abs(step) < 4e-16 || abs(s) == 1.0) break
            }
            return asin(s)
        }

        /** The latitude of the conformal function [t] (Snyder 7-9), by iteration. */
        fun phiOfT(t: Double): Double {
            var phi = PI / 2 - 2 * atan(t)
            repeat(12) {
                val es = e * sin(phi)
                val next = PI / 2 - 2 * atan(t * ((1 - es) / (1 + es)).pow(e / 2))
                if (abs(next - phi) < 1e-13) return next
                phi = next
            }
            return phi
        }
    }

    /**
     * A projection: from its coordinates in meters to the longitude (from the prime meridian) and latitude, in radians
     * ([inverse]), and back ([forward]).
     */
    private interface Projection {
        fun inverse(x: Double, y: Double, result: DoubleArray)
        fun forward(lambda: Double, phi: Double, result: DoubleArray)
    }

    private class Projector(
        private val toGeodetic: (Double, Double, DoubleArray) -> Unit,
        private val fromGeodetic: (Double, Double, DoubleArray) -> Unit,
    ) : Projection {
        override fun inverse(x: Double, y: Double, result: DoubleArray) = toGeodetic(x, y, result)
        override fun forward(lambda: Double, phi: Double, result: DoubleArray) = fromGeodetic(lambda, phi, result)
    }

    /** A node of the well-known text: KEYWORD[argument, ...], its arguments texts, numbers or nodes. */
    private class Node(val keyword: String, val arguments: List<Any>) {
        fun child(vararg keywords: String): Node? = arguments.firstOrNull { it is Node && it.keyword in keywords } as Node?
        fun children(keyword: String): List<Node> = arguments.filterIsInstance<Node>().filter { it.keyword == keyword }
        val text: String? get() = arguments.firstOrNull() as? String
        fun number(index: Int): Double? = arguments.getOrNull(index) as? Double
    }

    private class Parser(private val text: String) {
        private var at = 0

        fun node(): Node? {
            skipSpaces()
            val start = at
            while (at < text.length && (text[at].isLetterOrDigit() || text[at] == '_')) at++
            val keyword = text.substring(start, at).uppercase()
            skipSpaces()
            if (keyword.isEmpty() || at >= text.length || (text[at] != '[' && text[at] != '(')) return null
            at++
            val arguments = ArrayList<Any>()
            while (at < text.length) {
                skipSpaces()
                if (at >= text.length) break
                val c = text[at]
                when {
                    c == ']' || c == ')' -> {
                        at++
                        return Node(keyword, arguments)
                    }
                    c == ',' -> at++
                    c == '"' -> {
                        val end = text.indexOf('"', at + 1).let { if (it < 0) text.length else it }
                        arguments.add(text.substring(at + 1, end))
                        at = end + 1
                    }
                    c.isLetter() -> {
                        val mark = at
                        val child = node()
                        if (child != null) arguments.add(child)
                        else {
                            // A bare word (an axis direction)
                            at = mark
                            while (at < text.length && (text[at].isLetterOrDigit() || text[at] == '_')) at++
                            arguments.add(text.substring(mark, at))
                        }
                    }
                    else -> {
                        val mark = at
                        while (at < text.length && text[at] != ',' && text[at] != ']' && text[at] != ')') at++
                        text.substring(mark, at).trim().toDoubleOrNull()?.let { arguments.add(it) }
                    }
                }
            }
            return Node(keyword, arguments)
        }

        private fun skipSpaces() {
            while (at < text.length && text[at].isWhitespace()) at++
        }
    }

    companion object {
        private val WGS84 = Ellipsoid(6378137.0, 2 / 298.257223563 - 1 / (298.257223563 * 298.257223563))

        /**
         * The geographic CRS as good as WGS 84 for grids of heights (within a meter or two): WGS 84, ETRS89, NAD83,
         * GDA94 and GDA2020, NZGD2000, JGD2000 and JGD2011, in 2D and 3D.
         */
        private val WGS84_LIKE = setOf(4326, 4979, 4258, 4937, 4269, 6318, 4283, 7844, 4167, 4612, 6668)

        /** The longitudes and latitudes of WGS84, in degrees (EPSG:4326). */
        val WGS84_DEGREES: CoordinateSystem by sharedLazy { epsg(4326) }

        /**
         * The coordinate system of an EPSG [code] of the table of those most met (WGS 84 and its UTM zones, ETRS89 and
         * its UTM zones and LAEA Europe, NAD83 and its Conus Albers, the Web and World Mercator, the Swiss LV95 and LV03,
         * the British National Grid, Lambert-93, RD New, the Gauss-Krüger zones of Germany, Equal Earth about Greenwich,
         * the Americas and Asia-Pacific (8857 to 8859)): there is no database of EPSG here, give the well-known text of the
         * others ([parse]).
         */
        fun epsg(code: Int): CoordinateSystem {
            val text = epsgWkt(code) ?: throw IllegalArgumentException("EPSG:$code is not in the table of the systems most met: give its well-known text")
            return parse(text) ?: throw IllegalStateException("EPSG:$code: $text")
        }

        /** The coordinate system of "EPSG:code" (any case) or of a well-known text. */
        fun of(definition: String): CoordinateSystem {
            val code = Regex("""^\s*EPSG\s*:\s*(\d+)\s*$""", RegexOption.IGNORE_CASE).find(definition)?.groupValues?.get(1)?.toInt()
            return if (code != null) epsg(code) else parse(definition) ?: throw IllegalArgumentException("Not a coordinate system: $definition")
        }

        /**
         * The coordinate system of a PROJJSON object (as in GeoParquet): by its identifier when it is OGC:CRS84 or in the
         * table of [epsg], else from its datum, its ellipsoid and its projection; null for the kinds of systems that are
         * not of longitudes and latitudes or projected (geocentric, vertical, engineering...) and for what is not PROJJSON.
         */
        fun ofProjJson(json: String): CoordinateSystem? {
            val crs = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return null
            return ofProjJson(crs)
        }

        /** The coordinate system of a parsed PROJJSON object ([ofProjJson]). */
        fun ofProjJson(crs: JsonObject): CoordinateSystem? = ProjJson.coordinateSystem(crs)

        /**
         * The shifts to WGS84 of the datums of the grids most met, by a part of their names (those of ESRI and of the
         * EPSG, without spaces or underscores, in lower case): translations in meters, rotations in seconds of arc and
         * scale in parts per million, as the TOWGS84 of the well-known text (position vector). The first that matches.
         */
        private val SHIFTS: List<Pair<String, DoubleArray>> = listOf(
            "ch1903" to doubleArrayOf(674.374, 15.056, 405.346, 0.0, 0.0, 0.0, 0.0),
            "osgb" to doubleArrayOf(446.448, -125.157, 542.06, 0.15, 0.247, 0.842, -20.489),
            "ordnancesurveyofgreatbritain" to doubleArrayOf(446.448, -125.157, 542.06, 0.15, 0.247, 0.842, -20.489),
            "amersfoort" to doubleArrayOf(565.417, 50.3319, 465.552, -0.398957, 0.343988, -1.8774, 4.0725),
            "nouvelletriangulation" to doubleArrayOf(-168.0, -60.0, 320.0, 0.0, 0.0, 0.0, 0.0),
            "ntf" to doubleArrayOf(-168.0, -60.0, 320.0, 0.0, 0.0, 0.0, 0.0),
            "deutscheshauptdreiecksnetz" to doubleArrayOf(598.1, 73.7, 418.2, 0.202, 0.045, -2.455, 6.7),
            "dhdn" to doubleArrayOf(598.1, 73.7, 418.2, 0.202, 0.045, -2.455, 6.7),
            "militargeographische" to doubleArrayOf(577.326, 90.129, 463.919, 5.137, 1.474, 5.297, 2.4232),
            "mgi" to doubleArrayOf(577.326, 90.129, 463.919, 5.137, 1.474, 5.297, 2.4232),
            "belge1972" to doubleArrayOf(-106.869, 52.2978, -103.724, 0.3366, -0.457, 1.8422, -1.2747),
            "montemario" to doubleArrayOf(-104.1, -49.1, -9.9, 0.971, -2.917, 0.714, -11.68),
            "european1950" to doubleArrayOf(-87.0, -98.0, -121.0, 0.0, 0.0, 0.0, 0.0),
            "europeandatum1950" to doubleArrayOf(-87.0, -98.0, -121.0, 0.0, 0.0, 0.0, 0.0),
            "northamerican1927" to doubleArrayOf(-8.0, 160.0, 176.0, 0.0, 0.0, 0.0, 0.0),
            "northamericandatum1927" to doubleArrayOf(-8.0, 160.0, 176.0, 0.0, 0.0, 0.0, 0.0),
        )

        private fun normalized(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

        /** The coordinate system of the well-known [text] of a .prj file, null when it is not one. */
        fun parse(text: String): CoordinateSystem? {
            val root = Parser(text).node() ?: return null
            val projected = root.takeIf { it.keyword == "PROJCS" }
            val geographic = (if (projected != null) projected.child("GEOGCS") else root.takeIf { it.keyword == "GEOGCS" }) ?: return null
            val name = root.text ?: ""
            val datum = geographic.child("DATUM")
            val spheroid = datum?.child("SPHEROID", "ELLIPSOID")
            val a = spheroid?.number(1) ?: return null
            val inverseFlattening = spheroid.number(2) ?: 0.0
            val f = if (inverseFlattening == 0.0) 0.0 else 1 / inverseFlattening
            val ellipsoid = Ellipsoid(a, 2 * f - f * f)
            val angularUnit = geographic.child("UNIT")?.number(1) ?: (PI / 180)
            // The meridian of Paris is written in degrees by ESRI and in the unit of the angles (grads) by the OGC
            val primeMeridian = geographic.child("PRIMEM")?.let { node ->
                if ("paris" in normalized(node.text ?: "")) 2.33722917 * PI / 180 else (node.number(1) ?: 0.0) * angularUnit
            } ?: 0.0
            val shift = (datum.child("TOWGS84")?.let { node -> DoubleArray(7) { node.number(it) ?: 0.0 } }
                ?: normalized(datum.text ?: "").let { datumName -> SHIFTS.firstOrNull { it.first in datumName }?.second })
                ?.takeIf { values -> values.any { it != 0.0 } }
                ?.let { v ->
                    val seconds = PI / 180 / 3600
                    doubleArrayOf(v[0], v[1], v[2], v[3] * seconds, v[4] * seconds, v[5] * seconds, 1 + v[6] * 1e-6)
                }
            if (projected == null) return CoordinateSystem(name, ellipsoid, primeMeridian, angularUnit, shift, null, 1.0, null)

            val linearUnit = projected.children("UNIT").lastOrNull()?.number(1) ?: 1.0
            val kind = normalized(projected.child("PROJECTION")?.text ?: "")
            val parameters = projected.children("PARAMETER").mapNotNull { node -> node.number(1)?.let { normalized(node.text ?: "") to it } }.toMap()
            fun angle(vararg names: String): Double? = names.firstNotNullOfOrNull { parameters[it] }?.let { it * angularUnit }
            fun length(vararg names: String): Double = (names.firstNotNullOfOrNull { parameters[it] } ?: 0.0) * linearUnit
            val falseEasting = length("falseeasting")
            val falseNorthing = length("falsenorthing")
            val scale = parameters["scalefactor"] ?: 1.0
            val latitude0 = angle("latitudeoforigin", "latitudeofcenter", "latitudeofcentre") ?: 0.0
            val longitude0 = angle("centralmeridian", "longitudeofcenter", "longitudeofcentre", "longitudeoforigin") ?: 0.0
            // The Web Mercator of the tiles: a sphere of the radius of the ellipsoid, whatever the text says of it
            val webMercator = kind == "mercatorauxiliarysphere" || "popularvisualisation" in kind || "pseudomercator" in normalized(name) ||
                projected.children("EXTENSION").any { node -> node.arguments.any { it is String && "+nadgrids=@null" in it } }
            val projection: Projection? = when {
                webMercator -> mercator(Ellipsoid(a, 0.0), 1.0, longitude0, falseEasting, falseNorthing)
                kind == "transversemercator" || kind == "gausskruger" -> transverseMercator(ellipsoid, latitude0, longitude0, scale, falseEasting, falseNorthing)
                kind.startsWith("lambertconformalconic") -> {
                    val parallel1 = angle("standardparallel1") ?: latitude0
                    lambertConformalConic(ellipsoid, latitude0, longitude0, parallel1, angle("standardparallel2") ?: parallel1, scale, falseEasting, falseNorthing)
                }
                kind == "mercator" || kind == "mercator1sp" || kind == "mercator2sp" ->
                    mercator(ellipsoid, angle("standardparallel1")?.let { ellipsoid.m(it) } ?: scale, longitude0, falseEasting, falseNorthing)
                kind == "albers" || kind == "albersconicequalarea" -> angle("standardparallel1")?.let { parallel1 ->
                    albers(ellipsoid, latitude0, longitude0, parallel1, angle("standardparallel2") ?: parallel1, falseEasting, falseNorthing)
                }
                kind == "lambertazimuthalequalarea" && abs(abs(latitude0) - PI / 2) > 1e-6 ->
                    lambertAzimuthalEqualArea(ellipsoid, latitude0, longitude0, falseEasting, falseNorthing)
                kind == "doublestereographic" || kind == "obliquestereographic" ->
                    obliqueStereographic(ellipsoid, latitude0, longitude0, scale, falseEasting, falseNorthing)
                // The oblique Mercator of Switzerland (an azimuth of 90°), not the others of Hotine
                ("obliquemercator" in kind || "swissoblique" in kind) && abs((angle("azimuth") ?: (PI / 2)) - PI / 2) < 1e-9 ->
                    swissObliqueMercator(ellipsoid, latitude0, longitude0, scale, falseEasting, falseNorthing)
                kind == "equalearth" -> equalEarth(ellipsoid, longitude0, falseEasting, falseNorthing)
                else -> null
            }
            val unsupported = if (projection == null) (projected.child("PROJECTION")?.text ?: "?") else null
            return CoordinateSystem(name, ellipsoid, primeMeridian, angularUnit, shift, projection, linearUnit, unsupported)
        }

        /** Krüger's series to n⁴ (as Karney 2011), exact to a fraction of a millimeter within the zones of the grids. */
        private fun transverseMercator(e: Ellipsoid, phi0: Double, lambda0: Double, k0: Double, fe: Double, fn: Double): Projection {
            val f = 1 - sqrt(1 - e.e2)
            val n = f / (2 - f)
            val n2 = n * n; val n3 = n2 * n; val n4 = n3 * n
            val radius = e.a / (1 + n) * (1 + n2 / 4 + n4 / 64) * k0
            val alpha = doubleArrayOf(
                n / 2 - 2 * n2 / 3 + 5 * n3 / 16 + 41 * n4 / 180, 13 * n2 / 48 - 3 * n3 / 5 + 557 * n4 / 1440,
                61 * n3 / 240 - 103 * n4 / 140, 49561 * n4 / 161280,
            )
            val beta = doubleArrayOf(
                n / 2 - 2 * n2 / 3 + 37 * n3 / 96 - n4 / 360, n2 / 48 + n3 / 15 - 437 * n4 / 1440,
                17 * n3 / 480 - 37 * n4 / 840, 4397 * n4 / 161280,
            )
            val delta = doubleArrayOf(
                2 * n - 2 * n2 / 3 - 2 * n3 + 116 * n4 / 45, 7 * n2 / 3 - 8 * n3 / 5 - 227 * n4 / 45,
                56 * n3 / 15 - 136 * n4 / 35, 4279 * n4 / 630,
            )
            // The arc of the meridian to the latitude of the origin
            val chi0 = PI / 2 - 2 * atan(e.t(phi0))
            var xi0 = chi0
            for (j in 0..3) xi0 += alpha[j] * sin(2 * (j + 1) * chi0)
            return Projector({ x, y, result ->
                val xi = (y - fn) / radius + xi0
                val eta = (x - fe) / radius
                var xi1 = xi
                var eta1 = eta
                for (j in 0..3) {
                    xi1 -= beta[j] * sin(2 * (j + 1) * xi) * cosh(2 * (j + 1) * eta)
                    eta1 -= beta[j] * cos(2 * (j + 1) * xi) * sinh(2 * (j + 1) * eta)
                }
                val chi = asin((sin(xi1) / cosh(eta1)).coerceIn(-1.0, 1.0))
                var phi = chi
                for (j in 0..3) phi += delta[j] * sin(2 * (j + 1) * chi)
                result[0] = lambda0 + atan2(sinh(eta1), cos(xi1))
                result[1] = phi
            }, { lambda, phi, result ->
                val l = turn(lambda - lambda0)
                val chi = PI / 2 - 2 * atan(e.t(phi))
                val xiP = atan2(tan(chi), cos(l))
                val etaP = atanh(cos(chi) * sin(l))
                var xi = xiP
                var eta = etaP
                for (j in 0..3) {
                    xi += alpha[j] * sin(2 * (j + 1) * xiP) * cosh(2 * (j + 1) * etaP)
                    eta += alpha[j] * cos(2 * (j + 1) * xiP) * sinh(2 * (j + 1) * etaP)
                }
                result[0] = fe + radius * eta
                result[1] = fn + radius * (xi - xi0)
            })
        }

        /** Snyder (15): with two standard parallels, or one (the same twice) and a scale. */
        private fun lambertConformalConic(
            e: Ellipsoid, phi0: Double, lambda0: Double, phi1: Double, phi2: Double, k0: Double, fe: Double, fn: Double,
        ): Projection {
            val n = if (abs(phi1 - phi2) < 1e-10) sin(phi1) else (ln(e.m(phi1)) - ln(e.m(phi2))) / (ln(e.t(phi1)) - ln(e.t(phi2)))
            val scaled = e.a * k0 * e.m(phi1) / (n * e.t(phi1).pow(n))
            val rho0 = scaled * e.t(phi0).pow(n)
            return Projector({ x, y, result ->
                val dx = x - fe
                val dy = rho0 - (y - fn)
                val rho = sign(n) * sqrt(dx * dx + dy * dy)
                val theta = atan2(sign(n) * dx, sign(n) * dy)
                result[0] = theta / n + lambda0
                result[1] = if (rho == 0.0) sign(n) * PI / 2 else e.phiOfT((rho / scaled).pow(1 / n))
            }, { lambda, phi, result ->
                val rho = scaled * e.t(phi).pow(n)
                val theta = n * turn(lambda - lambda0)
                result[0] = fe + rho * sin(theta)
                result[1] = fn + rho0 - rho * cos(theta)
            })
        }

        /** Snyder (7), on the ellipsoid, or on a sphere when its eccentricity is zero. */
        private fun mercator(e: Ellipsoid, k0: Double, lambda0: Double, fe: Double, fn: Double): Projection = Projector({ x, y, result ->
            result[0] = (x - fe) / (e.a * k0) + lambda0
            result[1] = e.phiOfT(exp(-(y - fn) / (e.a * k0)))
        }, { lambda, phi, result ->
            result[0] = fe + e.a * k0 * turn(lambda - lambda0)
            result[1] = fn - e.a * k0 * ln(e.t(phi))
        })

        /** Snyder (14). */
        private fun albers(e: Ellipsoid, phi0: Double, lambda0: Double, phi1: Double, phi2: Double, fe: Double, fn: Double): Projection {
            val m1 = e.m(phi1)
            val n = if (abs(phi1 - phi2) < 1e-10) sin(phi1) else (m1 * m1 - e.m(phi2) * e.m(phi2)) / (e.q(phi2) - e.q(phi1))
            val c = m1 * m1 + n * e.q(phi1)
            val rho0 = e.a * sqrt(c - n * e.q(phi0)) / n
            return Projector({ x, y, result ->
                val dx = x - fe
                val dy = rho0 - (y - fn)
                val rho = sqrt(dx * dx + dy * dy)
                val q = (c - rho * rho * n * n / (e.a * e.a)) / n
                result[0] = lambda0 + atan2(sign(n) * dx, sign(n) * dy) / n
                result[1] = phiOfQ(e, q)
            }, { lambda, phi, result ->
                val rho = e.a * sqrt(c - n * e.q(phi)) / n
                val theta = n * turn(lambda - lambda0)
                result[0] = fe + rho * sin(theta)
                result[1] = fn + rho0 - rho * cos(theta)
            })
        }

        /**
         * An angle within a turn about zero, as PROJ's `adjlon`: an angle within π (and 1e-12) of zero as it is, so
         * that -π and π (longitudes -180° and 180° of a projection about Greenwich) stay on their sides of the map, west
         * and east, rather than both going to one edge; any other brought into [-π, π) by whole turns.
         */
        private fun turn(angle: Double): Double {
            if (abs(angle) < PI + 1e-12) return angle
            val a = angle + PI
            return a - 2 * PI * floor(a / (2 * PI)) - PI
        }

        /** The latitude of q (Snyder 3-16), by iteration. */
        private fun phiOfQ(e: Ellipsoid, q: Double): Double {
            var phi = asin((q / 2).coerceIn(-1.0, 1.0))
            if (e.e < 1e-9) return phi
            repeat(12) {
                val s = sin(phi)
                val one = 1 - e.e2 * s * s
                val step = one * one / (2 * cos(phi)) * (q / (1 - e.e2) - s / one + ln((1 - e.e * s) / (1 + e.e * s)) / (2 * e.e))
                phi += step
                if (abs(step) < 1e-13) return phi
            }
            return phi
        }

        /** Snyder (24), the oblique aspect on the ellipsoid. */
        private fun lambertAzimuthalEqualArea(e: Ellipsoid, phi1: Double, lambda0: Double, fe: Double, fn: Double): Projection {
            val qp = e.q(PI / 2)
            val beta1 = asin(e.q(phi1) / qp)
            val rq = e.a * sqrt(qp / 2)
            val d = e.a * e.m(phi1) / (rq * cos(beta1))
            return Projector({ x, y, result ->
                val dx = x - fe
                val dy = y - fn
                val rho = sqrt((dx / d) * (dx / d) + (d * dy) * (d * dy))
                if (rho < 1e-9) {
                    result[0] = lambda0
                    result[1] = phi1
                } else {
                    val ce = 2 * asin((rho / (2 * rq)).coerceIn(-1.0, 1.0))
                    val q = qp * (cos(ce) * sin(beta1) + d * dy * sin(ce) * cos(beta1) / rho)
                    result[0] = lambda0 + atan2(dx * sin(ce), d * rho * cos(beta1) * cos(ce) - d * d * dy * sin(beta1) * sin(ce))
                    result[1] = phiOfQ(e, q)
                }
            }, { lambda, phi, result ->
                val l = turn(lambda - lambda0)
                val beta = asin((e.q(phi) / qp).coerceIn(-1.0, 1.0))
                val b = rq * sqrt(2 / (1 + sin(beta1) * sin(beta) + cos(beta1) * cos(beta) * cos(l)))
                result[0] = fe + b * d * cos(beta) * sin(l)
                result[1] = fn + b / d * (cos(beta1) * sin(beta) - sin(beta1) * cos(beta) * cos(l))
            })
        }

        /** The oblique (double) stereographic of the EPSG (method 9809), as RD New of the Netherlands. */
        private fun obliqueStereographic(e: Ellipsoid, phi0: Double, lambda0: Double, k0: Double, fe: Double, fn: Double): Projection {
            val s0 = sin(phi0)
            val rho0 = e.a * (1 - e.e2) / (1 - e.e2 * s0 * s0).pow(1.5)
            val nu0 = e.a / sqrt(1 - e.e2 * s0 * s0)
            val radius = sqrt(rho0 * nu0)
            val n = sqrt(1 + e.e2 * cos(phi0).pow(4) / (1 - e.e2))
            val w1 = ((1 + s0) / (1 - s0) * ((1 - e.e * s0) / (1 + e.e * s0)).pow(e.e)).pow(n)
            val sinChi00 = (w1 - 1) / (w1 + 1)
            val c = (n + s0) * (1 - sinChi00) / ((n - s0) * (1 + sinChi00))
            val w2 = c * w1
            val chi0 = asin((w2 - 1) / (w2 + 1))
            val g = 2 * radius * k0 * tan(PI / 4 - chi0 / 2)
            val h = 4 * radius * k0 * tan(chi0) + g
            val sinChi0 = sin(chi0)
            val cosChi0 = cos(chi0)
            return Projector({ x, y, result ->
                val dx = x - fe
                val dy = y - fn
                val i = atan2(dx, h + dy)
                val j = atan2(dx, g - dy) - i
                val chi = chi0 + 2 * atan((dy - dx * tan(j / 2)) / (2 * radius * k0))
                val sinChi = sin(chi)
                val psi = 0.5 * ln((1 + sinChi) / (c * (1 - sinChi))) / n
                result[0] = (j + 2 * i) / n + lambda0
                result[1] = e.latitudeOfIsometric(psi)
            }, { lambda, phi, result ->
                val s = sin(phi)
                val w = c * ((1 + s) / (1 - s) * ((1 - e.e * s) / (1 + e.e * s)).pow(e.e)).pow(n)
                val chi = asin((w - 1) / (w + 1))
                val l = n * turn(lambda - lambda0)
                val b = 1 + sin(chi) * sinChi0 + cos(chi) * cosChi0 * cos(l)
                result[0] = fe + 2 * radius * k0 * cos(chi) * sin(l) / b
                result[1] = fn + 2 * radius * k0 * (sin(chi) * cosChi0 - cos(chi) * sinChi0 * cos(l)) / b
            })
        }

        /** The Swiss oblique Mercator (the oblique Mercator with an azimuth of 90°), as PROJ's somerc. */
        private fun swissObliqueMercator(e: Ellipsoid, phi0: Double, lambda0: Double, k0: Double, fe: Double, fn: Double): Projection {
            val half = e.e / 2
            val cp = cos(phi0)
            val sp = sin(phi0)
            val c = sqrt(1 + e.e2 * cp.pow(4) / (1 - e.e2))
            val sinP0 = sp / c
            val phiP0 = asin(sinP0)
            val cosP0 = cos(phiP0)
            val esp = sp * e.e
            val k = ln(tan(PI / 4 + phiP0 / 2)) - c * (ln(tan(PI / 4 + phi0 / 2)) - half * ln((1 + esp) / (1 - esp)))
            val kR = e.a * k0 * sqrt(1 - e.e2) / (1 - esp * esp)
            return Projector({ x, y, result ->
                // φ'' = gd((y − fn) / kR): its sine tanh, its cosine sech
                val u = exp((y - fn) / kR)
                val spp = (u - 1 / u) / (u + 1 / u)
                val cpp = 2 / (u + 1 / u)
                val lambdaPP = (x - fe) / kR
                val s = (cosP0 * spp + sinP0 * cpp * cos(lambdaPP)).coerceIn(-1.0, 1.0)
                val lambda = asin(cpp * sin(lambdaPP) / sqrt(1 - s * s))
                // the isometric latitude of φ' = asin(s) (ln tan(π/4 + φ'/2) = atanh(s)) less k, over c
                result[0] = lambda0 + lambda / c
                result[1] = e.latitudeOfIsometric((0.5 * ln((1 + s) / (1 - s)) - k) / c)
            }, { lambda, phi, result ->
                val es = e.e * sin(phi)
                val phiP = 2 * atan(exp(c * (ln(tan(PI / 4 + phi / 2)) - half * ln((1 + es) / (1 - es))) + k)) - PI / 2
                val lambdaP = c * turn(lambda - lambda0)
                val cosPhiP = cos(phiP)
                val phiPP = asin((cosP0 * sin(phiP) - sinP0 * cosPhiP * cos(lambdaP)).coerceIn(-1.0, 1.0))
                val lambdaPP = asin((cosPhiP * sin(lambdaP) / cos(phiPP)).coerceIn(-1.0, 1.0))
                result[0] = fe + kR * lambdaPP
                result[1] = fn + kR * ln(tan(PI / 4 + phiPP / 2))
            })
        }

        /**
         * Equal Earth (Šavrič, Patterson and Jenny 2018) on the ellipsoid, as PROJ's `eqearth` (EPSG method 1078): the
         * authalic latitude β, then the polynomial of the parametric latitude θ (sin θ = √3/2 sin β) on the sphere of
         * the same area, of radius a √(qp / 2). The inverse: θ by Newton's method, then the latitude of the authalic
         * one (Snyder 3-16).
         */
        private fun equalEarth(e: Ellipsoid, lambda0: Double, fe: Double, fn: Double): Projection {
            val a1 = 1.340264
            val a2 = -0.081106
            val a3 = 0.000893
            val a4 = 0.003796
            val m = sqrt(3.0) / 2
            val qp = e.q(PI / 2)
            val radius = e.a * sqrt(qp / 2)
            return Projector({ x, y, result ->
                val xs = (x - fe) / radius
                val ys = (y - fn) / radius
                // θ of y = θ (A1 + A2 θ² + θ⁶ (A3 + A4 θ²)), from θ = y (a few steps; the polynomial grows with θ)
                var theta = ys
                for (iteration in 0 until 12) {
                    val t2 = theta * theta
                    val t6 = t2 * t2 * t2
                    val step = (theta * (a1 + a2 * t2 + t6 * (a3 + a4 * t2)) - ys) / (a1 + 3 * a2 * t2 + t6 * (7 * a3 + 9 * a4 * t2))
                    theta -= step
                    if (abs(step) < 1e-14) break
                }
                val t2 = theta * theta
                val t6 = t2 * t2 * t2
                result[0] = lambda0 + m * xs * (a1 + 3 * a2 * t2 + t6 * (7 * a3 + 9 * a4 * t2)) / cos(theta)
                result[1] = phiOfQ(e, qp * (sin(theta) / m).coerceIn(-1.0, 1.0))
            }, { lambda, phi, result ->
                val sinBeta = (e.q(phi) / qp).coerceIn(-1.0, 1.0)
                val theta = asin(m * sinBeta)
                val t2 = theta * theta
                val t6 = t2 * t2 * t2
                result[0] = fe + radius * turn(lambda - lambda0) * cos(theta) / (m * (a1 + 3 * a2 * t2 + t6 * (7 * a3 + 9 * a4 * t2)))
                result[1] = fn + radius * theta * (a1 + a2 * t2 + t6 * (a3 + a4 * t2))
            })
        }
    }
}
