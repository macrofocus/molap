/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import org.molap.compression.Md5
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A deformation model, as PROJ's (`+proj=defmodel`, the format of LINZ: a JSON master file and GeoTIFF grids, as the
 * NZGD2000 deformation model of New Zealand), for [CoordinateSystem.withDeformationModel]: the displacement between
 * the coordinates of its [sourceCrs] and those of its [targetCrs] at an epoch, the sum over its components of the
 * offsets of their grids (east, north and up, in metres or degrees) times their time functions at that epoch:
 * - velocity: the years since its reference epoch;
 * - step and reverse step: 1 from its epoch on, or −1 before it;
 * - piecewise: linear between the scale factors of its epochs (a step where two are equal), zero, constant or linear
 *   before the first and after the last;
 * - exponential: the relaxation from an initial to a final scale factor after its reference epoch (until its end
 *   epoch), a constant before;
 * - constant.
 * The offsets of a grid interpolated bilinearly, or as geocentric vectors (geocentric_bilinear, for the grids near the
 * poles: the offsets of each node turned into a vector by its own directions east and north). The displacement read
 * at the source coordinates, added to them east and north by the radii of curvature of the ellipsoid (the addition
 * method) or through geocentric coordinates at the ellipsoid (the geocentric one, the height added after), as PROJ;
 * the inverse found by iteration. Outside the extent of the model or its time extent, no position (NaN).
 *
 * @author Luc Girardin
 */
class DeformationModel private constructor(
    /** The name of the model. */
    val name: String,
    /** The version of the model. */
    val version: String?,
    /** The CRS of the coordinates the model displaces (an EPSG code as "EPSG:4959"), as its master file says. */
    val sourceCrs: String?,
    /** The CRS of the displaced coordinates. */
    val targetCrs: String?,
    /** The CRS of the grids of the model. */
    val definitionCrs: String?,
    private val components: List<Component>,
    private val extent: DoubleArray?,
    private val firstEpoch: Double,
    private val lastEpoch: Double,
    /** The epoch the uncertainties are reckoned from (uncertainty_reference_epoch), NaN if the model gives none. */
    val uncertaintyEpoch: Double,
    private val geocentric: Boolean,
    private val degrees: Boolean,
) {
    /** A component: what it displaces, its grids and its time function. */
    private class Component(
        val description: String?,
        val horizontal: Boolean,
        val vertical: Boolean,
        val extent: DoubleArray?,
        /** Its bands: the offsets (east, north, vertical, those it has), then the variances of its uncertainties. */
        val rasters: List<GeoRaster>,
        val time: (Double) -> Double,
        /** Whether the horizontal offsets are interpolated as geocentric vectors (geocentric_bilinear). */
        val geocentric: Boolean,
        /** The file of its grid: the components of the same grid have their uncertainty scale factors added. */
        val file: String,
        /** The band of the variance of its horizontal uncertainty, -1 for its constant [horizontalUncertainty]. */
        val horizontalVarianceBand: Int,
        /** The band of the variance of its vertical uncertainty, -1 for its constant [verticalUncertainty]. */
        val verticalVarianceBand: Int,
        val horizontalUncertainty: Double,
        val verticalUncertainty: Double,
    ) {
        val bands: Int get() = rasters.firstOrNull()?.bands?.size ?: 0
        val displacementBands: Int get() = (if (horizontal) 2 else 0) + (if (vertical) 1 else 0)
    }

    /** The number of components of the model. */
    val componentCount: Int get() = components.size

    /**
     * The displacement east, north (metres, or degrees for a model in degrees) and up (metres) at the [longitude] and
     * [latitude] (degrees) at the [epoch] (decimal year), in [result]; false (and NaN) outside the extent of the model or
     * its time extent.
     */
    fun displacement(longitude: Double, latitude: Double, epoch: Double, result: DoubleArray): Boolean {
        result[0] = 0.0; result[1] = 0.0; result[2] = 0.0
        if (epoch.isNaN() || epoch < firstEpoch || epoch > lastEpoch || (extent != null && !inside(extent, longitude, latitude))) {
            result.fill(Double.NaN)
            return false
        }
        val values = DoubleArray(3)
        for (c in components) {
            if (c.displacementBands == 0) continue
            val factor = c.time(epoch)
            if (factor == 0.0) continue
            if (c.extent != null && !inside(c.extent, longitude, latitude)) continue
            val v = if (c.bands == values.size) values else DoubleArray(c.bands)
            if (!GeoRaster.valuesAt(c.rasters, longitude, latitude, v, if (c.geocentric && c.horizontal) EAST_NORTH else null)) continue
            if ((0 until c.displacementBands).any { v[it].isNaN() }) continue
            if (c.horizontal) {
                result[0] += factor * v[0]
                result[1] += factor * v[1]
            }
            if (c.vertical) result[2] += factor * v[c.displacementBands - 1]
        }
        return true
    }

    /**
     * The uncertainty of the displacement at the [longitude] and [latitude] (degrees) at the [epoch] (decimal year),
     * horizontal (a circular 95% confidence limit) and vertical (a 95% confidence limit) in metres, in [result], as the
     * format of the model defines it: each component's uncertainties (of its grid, interpolated as a weighted average of
     * their variances, or its constants) scaled by √|f(t) − f(t0)|, f its time function and t0 the uncertainty
     * reference epoch of the model (the scale factors of the components of the same grid added first), and combined as
     * the root sum of their squares; nothing of a component where the point is outside its extent or its grids. False
     * (and NaN) outside the extent of the model or its time extent.
     */
    fun uncertainty(longitude: Double, latitude: Double, epoch: Double, result: DoubleArray): Boolean {
        if (epoch.isNaN() || epoch < firstEpoch || epoch > lastEpoch || (extent != null && !inside(extent, longitude, latitude))) {
            result[0] = Double.NaN; result[1] = Double.NaN
            return false
        }
        // by grid: the sum of the changes of the time functions of its components, and its variances at the point
        val scales = LinkedHashMap<String, Double>()
        val variances = HashMap<String, DoubleArray>()
        for (c in components) {
            if (c.extent != null && !inside(c.extent, longitude, latitude)) continue
            val change = c.time(epoch) - (if (uncertaintyEpoch.isNaN()) 0.0 else c.time(uncertaintyEpoch))
            if (c.file !in variances) {
                val v = DoubleArray(c.bands)
                if (c.rasters.isEmpty() || !GeoRaster.valuesAt(c.rasters, longitude, latitude, v)) continue
                variances[c.file] = doubleArrayOf(
                    if (c.horizontalVarianceBand >= 0) v[c.horizontalVarianceBand] else c.horizontalUncertainty * c.horizontalUncertainty,
                    if (c.verticalVarianceBand >= 0) v[c.verticalVarianceBand] else c.verticalUncertainty * c.verticalUncertainty,
                )
            }
            scales[c.file] = (scales[c.file] ?: 0.0) + change
        }
        var horizontal = 0.0
        var vertical = 0.0
        for ((file, change) in scales) {
            val v = variances[file] ?: continue
            // the scale factor √|Δf| squared
            horizontal += abs(change) * v[0]
            vertical += abs(change) * v[1]
        }
        result[0] = sqrt(horizontal)
        result[1] = sqrt(vertical)
        return true
    }

    private fun inside(bbox: DoubleArray, longitude: Double, latitude: Double): Boolean {
        if (latitude < bbox[1] || latitude > bbox[3]) return false
        // the boxes of the Pacific go beyond 180°
        for (turn in doubleArrayOf(0.0, 360.0, -360.0)) if (longitude + turn >= bbox[0] && longitude + turn <= bbox[2]) return true
        return false
    }

    /**
     * The [longitude], [latitude] (degrees) and [height] of the source CRS displaced to the target CRS at the [epoch],
     * on the ellipsoid of semi-major axis [a] and squared eccentricity [e2], in [result]; NaN where the model is not.
     */
    fun forward(longitude: Double, latitude: Double, height: Double, epoch: Double, a: Double, e2: Double, result: DoubleArray) {
        val d = DoubleArray(3)
        if (!displacement(longitude, latitude, epoch, d)) {
            result[0] = Double.NaN; result[1] = Double.NaN; result[2] = Double.NaN
            return
        }
        apply(longitude, latitude, height, d, a, e2, result)
    }

    /** The source coordinates that [forward] displaces to the given ones, by iteration (as PROJ). */
    fun inverse(longitude: Double, latitude: Double, height: Double, epoch: Double, a: Double, e2: Double, result: DoubleArray) {
        var lon = longitude
        var lat = latitude
        val shifted = DoubleArray(3)
        val d = DoubleArray(3)
        for (iteration in 0 until 20) {
            if (!displacement(lon, lat, epoch, d)) {
                result[0] = Double.NaN; result[1] = Double.NaN; result[2] = Double.NaN
                return
            }
            apply(lon, lat, height, d, a, e2, shifted)
            val dLon = shifted[0] - longitude
            val dLat = shifted[1] - latitude
            lon -= dLon
            lat -= dLat
            if (abs(dLon) < 1e-12 && abs(dLat) < 1e-12) break
        }
        displacement(lon, lat, epoch, d)
        result[0] = lon
        result[1] = lat
        result[2] = height - d[2]
    }

    private fun apply(longitude: Double, latitude: Double, height: Double, d: DoubleArray, a: Double, e2: Double, result: DoubleArray) {
        val phi = latitude * DEG
        val lambda = longitude * DEG
        if (degrees) {
            result[0] = longitude + d[0]
            result[1] = latitude + d[1]
            result[2] = height + d[2]
        } else if (!geocentric) {
            val s = sin(phi)
            val w = 1 - e2 * s * s
            val n = a / sqrt(w)
            val m = a * (1 - e2) / (w * sqrt(w))
            result[0] = longitude + d[0] / (n * cos(phi)) / DEG
            result[1] = latitude + d[1] / m / DEG
            result[2] = height + d[2]
        } else {
            val sinPhi = sin(phi); val cosPhi = cos(phi)
            val sinLambda = sin(lambda); val cosLambda = cos(lambda)
            val nu = a / sqrt(1 - e2 * sinPhi * sinPhi)
            // the point on the ellipsoid displaced (as PROJ: the height added after, not scaling the offsets)
            val x = nu * cosPhi * cosLambda - sinLambda * d[0] - sinPhi * cosLambda * d[1] + cosPhi * cosLambda * d[2]
            val y = nu * cosPhi * sinLambda + cosLambda * d[0] - sinPhi * sinLambda * d[1] + cosPhi * sinLambda * d[2]
            val z = nu * (1 - e2) * sinPhi + cosPhi * d[1] + sinPhi * d[2]
            val r = sqrt(x * x + y * y)
            val p = geodeticLatitude(r, z, a, e2)
            result[0] = atan2(y, x) / DEG
            result[1] = p / DEG
            result[2] = height + r * cos(p) + z * sin(p) - a * sqrt(1 - e2 * sin(p) * sin(p))
        }
    }

    override fun toString(): String = "Deformation model $name${version?.let { " $it" } ?: ""} (${components.size} components)"

    companion object {
        private const val DEG = kotlin.math.PI / 180

        /** The bands of the east and north offsets of a horizontal or 3d component. */
        private val EAST_NORTH = intArrayOf(0, 1)

        /**
         * The model of the JSON of its master file, the bytes of its grids given by [file] from their file names (as
         * the master file names them: the files of the same directory), each checked against the MD5 checksum the
         * master file gives of it (md5_checksum) unless not [verifyChecksums]: a grid that is not the one the model was
         * published with refused.
         */
        fun parse(json: String, verifyChecksums: Boolean = true, file: (String) -> ByteArray): DeformationModel {
            val root = Json.parseToJsonElement(json).jsonObject
            require(root.string("file_type") == "deformation_model_master_file") { "Not the master file of a deformation model" }
            val unit = root.string("horizontal_offset_unit") ?: "metre"
            require(unit == "metre" || unit == "degree") { "Horizontal offsets in $unit" }
            val method = root.string("horizontal_offset_method") ?: "addition"
            require(method == "addition" || method == "geocentric") { "The horizontal offsets applied by $method" }
            require(root.string("vertical_offset_unit").let { it == null || it == "metre" }) { "Vertical offsets in ${root.string("vertical_offset_unit")}" }
            // the only uncertainties the format defines
            require(root.string("horizontal_uncertainty_type").let { it == null || it == "circular 95% confidence limit" }) {
                "Horizontal uncertainties of ${root.string("horizontal_uncertainty_type")}"
            }
            require(root.string("vertical_uncertainty_type").let { it == null || it == "95% confidence limit" }) {
                "Vertical uncertainties of ${root.string("vertical_uncertainty_type")}"
            }
            for (key in listOf("horizontal_uncertainty_unit", "vertical_uncertainty_unit")) {
                require(root.string(key).let { it == null || it == "metre" }) { "Uncertainties in ${root.string(key)}" }
            }
            val timeExtent = root["time_extent"]?.jsonObject
            val components = (root["components"] as? JsonArray ?: throw IllegalArgumentException("A deformation model without components")).map { element ->
                val c = element.jsonObject
                val type = c.string("displacement_type") ?: "none"
                val horizontal = type == "horizontal" || type == "3d"
                val vertical = type == "vertical" || type == "3d"
                val spatial = c["spatial_model"]?.jsonObject ?: throw IllegalArgumentException("A component without its spatial model")
                require(spatial.string("type") == "GeoTIFF") { "A spatial model of ${spatial.string("type")}, not GeoTIFF" }
                val interpolation = spatial.string("interpolation_method") ?: "bilinear"
                require(interpolation == "bilinear" || interpolation == "geocentric_bilinear") {
                    "The interpolation $interpolation (bilinear or geocentric_bilinear)"
                }
                require(interpolation == "bilinear" || unit == "metre") { "Offsets in degrees interpolated geocentrically" }
                val filename = spatial.string("filename") ?: throw IllegalArgumentException("A spatial model without its file")
                val uncertaintyType = c.string("uncertainty_type") ?: "none"
                require(uncertaintyType in setOf("none", "horizontal", "vertical", "3d")) { "Unknown uncertainty type: $uncertaintyType" }
                val horizontalGrid = uncertaintyType == "horizontal" || uncertaintyType == "3d"
                val verticalGrid = uncertaintyType == "vertical" || uncertaintyType == "3d"
                val displacements = (if (horizontal) listOf("east_offset", "north_offset") else emptyList()) + (if (vertical) listOf("vertical_offset") else emptyList())
                val descriptions = displacements + (if (horizontalGrid) listOf("horizontal_uncertainty") else emptyList()) +
                    (if (verticalGrid) listOf("vertical_uncertainty") else emptyList())
                val bytes = if (descriptions.isEmpty()) null else file(filename)
                val checksum = spatial.string("md5_checksum")
                if (bytes != null && verifyChecksums && checksum != null) {
                    val actual = Md5.hex(bytes)
                    require(actual.equals(checksum.trim(), ignoreCase = true)) {
                        "The MD5 checksum of $filename is $actual, not $checksum as the master file says: not the grid of the model"
                    }
                }
                val rasters = if (bytes == null) emptyList() else
                    GeoRaster.readGeoTiff(bytes, setOf("DEFORMATION_MODEL"), descriptions) { u ->
                        when (u) { null, "metre", "metres", "degree", "degrees" -> 1.0; "millimetre", "millimetres" -> 0.001; else -> null }
                    }.rasters
                // the uncertainties as their variances: their bilinear interpolation the weighted average of the variances
                for (r in rasters) for (b in displacements.size until descriptions.size) {
                    val band = r.bands[b]
                    for (i in band.indices) band[i] = band[i] * band[i]
                }
                Component(
                    c.string("description"), horizontal, vertical, bbox(c), rasters, timeFunction(c["time_function"]?.jsonObject),
                    interpolation == "geocentric_bilinear", filename,
                    if (horizontalGrid) displacements.size else -1, if (verticalGrid) displacements.size + (if (horizontalGrid) 1 else 0) else -1,
                    c.number("horizontal_uncertainty") ?: 0.0, c.number("vertical_uncertainty") ?: 0.0,
                )
            }
            return DeformationModel(
                root.string("name") ?: "", root.string("version"), root.string("source_crs"), root.string("target_crs"), root.string("definition_crs"),
                components, bbox(root),
                timeExtent?.string("first")?.let(::decimalYear) ?: Double.NEGATIVE_INFINITY,
                timeExtent?.string("last")?.let(::decimalYear) ?: Double.POSITIVE_INFINITY,
                (root.string("uncertainty_reference_epoch") ?: root.string("reference_epoch"))?.let(::decimalYear) ?: Double.NaN,
                method == "geocentric", unit == "degree",
            )
        }

        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.content.toDoubleOrNull() }

        private fun bbox(o: JsonObject): DoubleArray? {
            val extent = o["extent"]?.jsonObject ?: return null
            if (extent.string("type") != "bbox") return null
            val box = extent["parameters"]?.jsonObject?.get("bbox")?.jsonArray ?: return null
            return DoubleArray(4) { box[it].jsonPrimitive.content.toDouble() }
        }

        /** The time function of a component, of an epoch (decimal year) to a scale factor, as PROJ evaluates them. */
        private fun timeFunction(f: JsonObject?): (Double) -> Double {
            val type = f?.string("type") ?: "constant"
            val p = f?.get("parameters")?.jsonObject ?: JsonObject(emptyMap())
            fun epoch(key: String) = p.string(key)?.let(::decimalYear) ?: throw IllegalArgumentException("A $type time function without its $key")
            return when (type) {
                "constant" -> { _ -> 1.0 }
                "velocity" -> { val reference = epoch("reference_epoch"); { t -> t - reference } }
                "step" -> { val step = epoch("step_epoch"); { t -> if (t < step) 0.0 else 1.0 } }
                "reverse_step" -> { val step = epoch("step_epoch"); { t -> if (t < step) -1.0 else 0.0 } }
                "piecewise" -> {
                    val before = p.string("before_first") ?: "zero"
                    val after = p.string("after_last") ?: "zero"
                    val model = (p["model"]?.jsonArray ?: JsonArray(emptyList())).map { m ->
                        val o = m.jsonObject
                        decimalYear(o.string("epoch")!!) to (o.number("scale_factor") ?: 0.0)
                    }
                    piecewise(model, before, after)
                }
                "exponential" -> {
                    val reference = epoch("reference_epoch")
                    val end = p.string("end_epoch")?.let(::decimalYear)
                    val relaxation = p.number("relaxation_constant") ?: throw IllegalArgumentException("An exponential time function without its relaxation_constant")
                    val before = p.number("before_scale_factor") ?: 0.0
                    val initial = p.number("initial_scale_factor") ?: 0.0
                    val final = p.number("final_scale_factor") ?: 1.0
                    { t ->
                        if (t < reference) before else {
                            val u = if (end != null && t > end) end else t
                            initial + (final - initial) * (1 - exp(-(u - reference) / relaxation))
                        }
                    }
                }
                else -> throw IllegalArgumentException("Unknown time function: $type")
            }
        }

        private fun piecewise(model: List<Pair<Double, Double>>, before: String, after: String): (Double) -> Double = { t ->
            if (model.isEmpty()) 0.0 else {
                val (e0, s0) = model.first()
                if (t < e0) when {
                    before == "zero" -> 0.0
                    before == "constant" || model.size == 1 -> s0
                    else -> model[1].let { (e1, s1) -> if (e1 == e0) s0 else s0 + (s1 - s0) * (t - e0) / (e1 - e0) }
                } else {
                    var value: Double? = null
                    for (i in 1 until model.size) {
                        val (ei, si) = model[i]
                        if (t < ei) {
                            val (eh, sh) = model[i - 1]
                            value = sh + (si - sh) * (t - eh) / (ei - eh)
                            break
                        }
                    }
                    value ?: run {
                        val (en, sn) = model.last()
                        when {
                            after == "zero" -> 0.0
                            after == "constant" || model.size == 1 -> sn
                            else -> model[model.size - 2].let { (em, sm) -> if (em == en) sn else sm + (sn - sm) * (t - em) / (en - em) }
                        }
                    }
                }
            }
        }

        /** The decimal year of an ISO 8601 date and time ("2009-07-15T00:00:00Z"), as PROJ reckons it. */
        internal fun decimalYear(iso: String): Double {
            val m = Regex("""^\s*(-?\d{4})-(\d{2})-(\d{2})(?:[T ](\d{2}):(\d{2})(?::(\d{2}(?:\.\d+)?))?)?\s*Z?\s*$""").find(iso)
                ?: throw IllegalArgumentException("Not an ISO 8601 date: $iso")
            val year = m.groupValues[1].toInt()
            val month = m.groupValues[2].toInt()
            val day = m.groupValues[3].toInt()
            val hour = m.groupValues[4].toIntOrNull() ?: 0
            val minute = m.groupValues[5].toIntOrNull() ?: 0
            val second = m.groupValues[6].toDoubleOrNull() ?: 0.0
            val leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0
            val days = intArrayOf(31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
            var dayOfYear = day - 1
            for (k in 0 until month - 1) dayOfYear += days[k]
            return year + (dayOfYear + (hour + (minute + second / 60) / 60) / 24) / (if (leap) 366.0 else 365.0)
        }
    }
}
