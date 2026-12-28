/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.double
import java.io.File
import kotlin.math.cos
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The coordinate systems of PROJJSON without their identifiers (src/jvmTest/resources/projjson, by its generate.py):
 * read from their datums and projections, their points converted to WGS84 as pyproj (PROJ) converts them.
 */
class ProjJsonTest {
    private val cases = Json.parseToJsonElement(File(javaClass.getResource("/projjson/cases.json")!!.toURI()).readText()).jsonArray

    @Test
    fun convertsAsProj() {
        val unsupported = ArrayList<String>()
        val failures = ArrayList<String>()
        for (case in cases) {
            val name = case.jsonObject["name"]!!.jsonPrimitive.content
            val system = CoordinateSystem.ofProjJson(case.jsonObject["projjson"]!!.jsonObject)
            if (system == null || !system.isSupported) {
                unsupported += name
                continue
            }
            for (point in case.jsonObject["points"]!!.jsonArray) {
                val (x, y, longitude, latitude) = point.jsonArray.map { it.jsonPrimitive.double }
                val converted = system.toWgs84(x, y)
                val dy = (converted[1] - latitude) * 111_320.0
                val dx = (converted[0] - longitude) * 111_320.0 * cos(Math.toRadians(latitude))
                val meters = sqrt(dx * dx + dy * dy)
                // A centimeter, as PROJ with the same shift of the datum
                if (!(meters < 0.01)) failures += "$name ($x, $y): (${converted[0]}, ${converted[1]}), $meters m from ($longitude, $latitude)"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        // The polar stereographic and the cylindrical equal-area projections are not of CoordinateSystem
        assertEquals(listOf("EPSG:3413", "EPSG:6933"), unsupported)
    }

    /** Those of the table of EPSG codes read from their PROJJSON as from their well-known text. */
    @Test
    fun asTheTable() {
        for (code in listOf(2056, 21781, 3857, 3395, 27700, 2154, 3035, 28992, 31467, 5070, 32632, 25832)) {
            val case = cases.first { it.jsonObject["name"]!!.jsonPrimitive.content == "EPSG:$code" }.jsonObject
            val fromJson = CoordinateSystem.ofProjJson(case["projjson"]!!.jsonObject)!!
            val table = CoordinateSystem.epsg(code)
            for (point in case["points"]!!.jsonArray) {
                val (x, y) = point.jsonArray.map { it.jsonPrimitive.double }
                val a = fromJson.toWgs84(x, y)
                val b = table.toWgs84(x, y)
                assertEquals(b[0], a[0], 1e-9, "EPSG:$code longitude")
                assertEquals(b[1], a[1], 1e-9, "EPSG:$code latitude")
            }
        }
    }

    /** Identified by OGC:CRS84 or a code of the table; a geocentric system is not one of longitudes and latitudes. */
    @Test
    fun identifiers() {
        assertTrue(CoordinateSystem.ofProjJson("""{"type":"GeographicCRS","name":"WGS 84 (CRS84)","id":{"authority":"OGC","code":"CRS84"}}""")!!.isWgs84)
        assertEquals(CoordinateSystem.epsg(2056).name, CoordinateSystem.ofProjJson("""{"type":"ProjectedCRS","name":"x","id":{"authority":"EPSG","code":2056}}""")!!.name)
        assertEquals(null, CoordinateSystem.ofProjJson("""{"type":"GeodeticCRS","name":"WGS 84","datum":{"name":"WGS84","ellipsoid":{"name":"WGS 84","semi_major_axis":6378137,"inverse_flattening":298.257223563}},"coordinate_system":{"subtype":"Cartesian","axis":[]}}"""))
        assertEquals(null, CoordinateSystem.ofProjJson("not json"))
    }
}
