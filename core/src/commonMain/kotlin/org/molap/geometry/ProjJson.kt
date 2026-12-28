/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.PI

/**
 * The coordinate systems of PROJJSON (https://proj.org/specifications/projjson.html), as GeoParquet gives them: by
 * their identifier when it is one of the table of EPSG codes ([CoordinateSystem.epsg]) or OGC:CRS84, else rewritten as
 * the well-known text of a .prj file that [CoordinateSystem.parse] reads (geographic and projected systems, the
 * horizontal part of a compound one, the TOWGS84 of a bound one).
 *
 * @author Luc Girardin
 */
internal object ProjJson {
    private const val DEGREE = PI / 180

    fun coordinateSystem(crs: JsonObject): CoordinateSystem? {
        identified(crs)?.let { return it }
        return wkt(crs)?.let { CoordinateSystem.parse(it) }
    }

    /** The system of the identifier of [crs] (or of the horizontal part or source of the system it is made of). */
    private fun identified(crs: JsonObject): CoordinateSystem? {
        when (crs.string("type")) {
            "CompoundCRS" -> return (crs["components"] as? JsonArray)?.firstOrNull()?.let { it as? JsonObject }?.let { identified(it) }
            "BoundCRS" -> return null
        }
        val id = crs["id"] as? JsonObject ?: (crs["ids"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val authority = id.string("authority")?.uppercase()
        val code = (id["code"] as? JsonPrimitive)?.content ?: return null
        return when {
            authority == "OGC" && code.uppercase() == "CRS84" -> CoordinateSystem.WGS84_DEGREES
            authority == "EPSG" -> code.toIntOrNull()?.takeIf { epsgWkt(it) != null }?.let { CoordinateSystem.epsg(it) }
            else -> null
        }
    }

    /** The well-known text (version 1) of [crs], null for the kinds of systems it cannot be written as. */
    fun wkt(crs: JsonObject): String? = when (crs.string("type")) {
        "GeographicCRS", "GeodeticCRS" -> geographic(crs, null)
        "ProjectedCRS" -> projected(crs, null)
        "CompoundCRS" -> (crs["components"] as? JsonArray)?.firstOrNull()?.let { it as? JsonObject }?.let { wkt(it) }
        "BoundCRS" -> {
            val source = crs["source_crs"] as? JsonObject
            val toWgs84 = (crs["transformation"] as? JsonObject)?.let { toWgs84(it) }
            when (source?.string("type")) {
                "GeographicCRS", "GeodeticCRS" -> geographic(source, toWgs84)
                "ProjectedCRS" -> projected(source, toWgs84)
                else -> null
            }
        }
        // A projected system without a type, as some writers leave it out
        null -> if (crs["conversion"] != null) projected(crs, null) else if (crs["datum"] != null || crs["datum_ensemble"] != null) geographic(crs, null) else null
        else -> null
    }

    private fun geographic(crs: JsonObject, toWgs84: DoubleArray?): String? {
        // Geocentric systems (of X, Y and Z) are not of longitudes and latitudes
        val system = crs["coordinate_system"] as? JsonObject
        if (system != null && system.string("subtype") == "Cartesian") return null
        val datum = crs["datum"] as? JsonObject ?: crs["datum_ensemble"] as? JsonObject ?: return null
        val ellipsoid = datum["ellipsoid"] as? JsonObject ?: return null
        val a = length(ellipsoid["semi_major_axis"]) ?: length(ellipsoid["radius"]) ?: return null
        val inverseFlattening = ellipsoid.number("inverse_flattening")
            ?: length(ellipsoid["semi_minor_axis"])?.let { b -> if (b == a) 0.0 else a / (a - b) }
            ?: 0.0
        val angular = axisUnit(system, DEGREE)
        val primeMeridian = (datum["prime_meridian"] as? JsonObject ?: crs["prime_meridian"] as? JsonObject)
        val meridianName = primeMeridian?.string("name") ?: "Greenwich"
        val meridian = primeMeridian?.get("longitude")?.let { angle(it) }?.let { it / angular } ?: 0.0
        val shift = toWgs84?.joinToString(",", ",TOWGS84[", "]") { number(it) } ?: ""
        return "GEOGCS[${quoted(crs.string("name") ?: "")},DATUM[${quoted(datum.string("name") ?: "")}," +
            "SPHEROID[${quoted(ellipsoid.string("name") ?: "")},${number(a)},${number(inverseFlattening)}]$shift]," +
            "PRIMEM[${quoted(meridianName)},${number(meridian)}],UNIT[\"unit\",${number(angular)}]]"
    }

    private fun projected(crs: JsonObject, toWgs84: DoubleArray?): String? {
        val base = crs["base_crs"] as? JsonObject ?: return null
        val geographic = geographic(base, toWgs84) ?: return null
        val conversion = crs["conversion"] as? JsonObject ?: return null
        val method = (conversion["method"] as? JsonObject)?.string("name") ?: return null
        val angular = axisUnit(base["coordinate_system"] as? JsonObject, DEGREE)
        val linear = axisUnit(crs["coordinate_system"] as? JsonObject, 1.0)
        val parameters = (conversion["parameters"] as? JsonArray).orEmpty().mapNotNull { element ->
            val parameter = element as? JsonObject ?: return@mapNotNull null
            val name = PARAMETERS[normalized(parameter.string("name") ?: "")] ?: return@mapNotNull null
            val value = parameter.number("value") ?: return@mapNotNull null
            val unit = parameter["unit"]
            val converted = when (unitKind(unit)) {
                UnitKind.ANGULAR -> value * factor(unit, DEGREE) / angular
                UnitKind.LINEAR -> value * factor(unit, 1.0) / linear
                UnitKind.SCALE -> value * factor(unit, 1.0)
            }
            "PARAMETER[\"$name\",${number(converted)}]"
        }
        val projection = METHODS[normalized(method)] ?: method.replace(' ', '_')
        return "PROJCS[${quoted(crs.string("name") ?: "")},$geographic,PROJECTION[${quoted(projection)}]," +
            parameters.joinToString("") { "$it," } + "UNIT[\"unit\",${number(linear)}]]"
    }

    /** The TOWGS84 of a transformation to WGS84 (translations in m, rotations in seconds of arc, scale in ppm), position vector. */
    private fun toWgs84(transformation: JsonObject): DoubleArray? {
        val method = normalized((transformation["method"] as? JsonObject)?.string("name") ?: return null)
        val frame = "coordinateframe" in method
        if (!frame && "positionvector" !in method && "geocentrictranslation" !in method) return null
        val values = DoubleArray(7)
        for (element in (transformation["parameters"] as? JsonArray).orEmpty()) {
            val parameter = element as? JsonObject ?: continue
            val value = parameter.number("value") ?: continue
            val unit = parameter["unit"]
            val name = normalized(parameter.string("name") ?: "")
            val arcSecond = DEGREE / 3600
            when (name) {
                "xaxistranslation" -> values[0] = value * factor(unit, 1.0)
                "yaxistranslation" -> values[1] = value * factor(unit, 1.0)
                "zaxistranslation" -> values[2] = value * factor(unit, 1.0)
                "xaxisrotation" -> values[3] = value * factor(unit, arcSecond) / arcSecond
                "yaxisrotation" -> values[4] = value * factor(unit, arcSecond) / arcSecond
                "zaxisrotation" -> values[5] = value * factor(unit, arcSecond) / arcSecond
                "scaledifference" -> values[6] = value * factor(unit, 1e-6) / 1e-6
            }
        }
        // The coordinate frame rotations are those of the position vector, the other way
        if (frame) for (i in 3..5) values[i] = -values[i]
        return values
    }

    private enum class UnitKind { ANGULAR, LINEAR, SCALE }

    private fun unitKind(unit: JsonElement?): UnitKind = when (unit) {
        is JsonPrimitive -> when (unit.content) {
            "degree", "arc-second", "grad", "radian" -> UnitKind.ANGULAR
            "unity" -> UnitKind.SCALE
            else -> UnitKind.LINEAR
        }
        is JsonObject -> when (unit.string("type")) {
            "AngularUnit" -> UnitKind.ANGULAR
            "ScaleUnit" -> UnitKind.SCALE
            else -> UnitKind.LINEAR
        }
        // Without a unit, the value is kept as it is: in the degrees and meters of the systems most met
        else -> UnitKind.SCALE
    }

    /** The radians or meters (or units) of one [unit], [default] when it is not said. */
    private fun factor(unit: JsonElement?, default: Double): Double = when (unit) {
        is JsonPrimitive -> when (unit.content) {
            "degree" -> DEGREE
            "arc-second" -> DEGREE / 3600
            "grad" -> PI / 200
            "radian", "metre", "unity" -> 1.0
            else -> default
        }
        is JsonObject -> unit.number("conversion_factor") ?: default
        else -> default
    }

    /** The factor of the unit of the first axis of a coordinate system. */
    private fun axisUnit(system: JsonObject?, default: Double): Double =
        ((system?.get("axis") as? JsonArray)?.firstOrNull() as? JsonObject)?.get("unit")?.let { factor(it, default) } ?: default

    /** A length in meters: a number, or a value with its unit. */
    private fun length(element: JsonElement?): Double? = when (element) {
        is JsonPrimitive -> element.doubleOrNull
        is JsonObject -> element.number("value")?.let { it * factor(element["unit"], 1.0) }
        else -> null
    }

    /** An angle in radians: a number of degrees, or a value with its unit. */
    private fun angle(element: JsonElement): Double? = when (element) {
        is JsonPrimitive -> element.doubleOrNull?.let { it * DEGREE }
        is JsonObject -> element.number("value")?.let { it * factor(element["unit"], DEGREE) }
        else -> null
    }

    /** The names of the parameters of the EPSG, as in the well-known texts of ESRI and the OGC (version 1). */
    private val PARAMETERS = mapOf(
        "latitudeofnaturalorigin" to "latitude_of_origin",
        "longitudeofnaturalorigin" to "central_meridian",
        "scalefactoratnaturalorigin" to "scale_factor",
        "falseeasting" to "false_easting",
        "falsenorthing" to "false_northing",
        "latitudeoffalseorigin" to "latitude_of_origin",
        "longitudeoffalseorigin" to "central_meridian",
        "latitudeof1ststandardparallel" to "standard_parallel_1",
        "latitudeof2ndstandardparallel" to "standard_parallel_2",
        "latitudeofstandardparallel" to "standard_parallel_1",
        "eastingatfalseorigin" to "false_easting",
        "northingatfalseorigin" to "false_northing",
        "latitudeofprojectioncentre" to "latitude_of_center",
        "longitudeofprojectioncentre" to "longitude_of_center",
        "azimuthofinitialline" to "azimuth",
        "anglefromrectifiedtoskewgrid" to "rectified_grid_angle",
        "scalefactoroninitialline" to "scale_factor",
        "eastingatprojectioncentre" to "false_easting",
        "northingatprojectioncentre" to "false_northing",
    )

    /** The names of the methods of the EPSG, as the projections of the well-known texts of version 1. */
    private val METHODS = mapOf(
        "transversemercator" to "Transverse_Mercator",
        "lambertconicconformal2sp" to "Lambert_Conformal_Conic_2SP",
        "lambertconicconformal1sp" to "Lambert_Conformal_Conic_1SP",
        "mercatorvarianta" to "Mercator_1SP",
        "mercatorvariantb" to "Mercator_2SP",
        "popularvisualisationpseudomercator" to "Popular_Visualisation_Pseudo_Mercator",
        "albersequalarea" to "Albers_Conic_Equal_Area",
        "lambertazimuthalequalarea" to "Lambert_Azimuthal_Equal_Area",
        "obliquestereographic" to "Oblique_Stereographic",
        // The oblique Mercator of Switzerland; the variant A, of another false origin, is left unsupported
        "hotineobliquemercatorvariantb" to "Hotine_Oblique_Mercator_Azimuth_Center",
        "equalearth" to "Equal_Earth",
    )

    private fun normalized(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

    private fun quoted(text: String) = "\"" + text.replace('"', '\'') + "\""

    private fun number(value: Double): String = if (value == kotlin.math.floor(value) && kotlin.math.abs(value) < 1e15) value.toLong().toString() else value.toString()

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.intOrNull?.toDouble() }
}
