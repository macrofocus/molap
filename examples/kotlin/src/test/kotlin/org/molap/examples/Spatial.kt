/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.Point
import org.macrofocus.kts.io.WKTReader
import org.molap.dataframe.JoinType
import org.molap.dataframe.OverlayHow
import org.molap.dataframe.SpatialPredicate
import org.molap.dataframe.area
import org.molap.dataframe.buffer
import org.molap.dataframe.clip
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.dissolve
import org.molap.dataframe.overlay
import org.molap.dataframe.sjoin
import org.molap.dataframe.sjoinNearest
import org.molap.dataframe.toCrs
import org.molap.geometry.CoordinateSystem
import org.macrofocus.kts.geom.Envelope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Spatial {
    // tag::data[]
    val wkt = WKTReader()

    // cities as points, in longitudes and latitudes (WGS 84)
    val cities = columnStoreOf(
        "city" to dataColumnOf("Zurich", "Geneva", "Basel", "Bern"),
        "geometry" to dataColumnOf(Geometry::class, listOf(
            wkt.read("POINT (8.5417 47.3769)"), wkt.read("POINT (6.1432 46.2044)"),
            wkt.read("POINT (7.5886 47.5596)"), wkt.read("POINT (7.4474 46.9480)"),
        )),
    )

    // two zones, as rough rectangles
    val zones = columnStoreOf(
        "zone" to dataColumnOf("north", "south-west"),
        "geometry" to dataColumnOf(Geometry::class, listOf(
            wkt.read("POLYGON ((7 47.2, 9.5 47.2, 9.5 47.9, 7 47.9, 7 47.2))"),
            wkt.read("POLYGON ((5.9 46, 7.8 46, 7.8 47.2, 5.9 47.2, 5.9 46))"),
        )),
    )
    // end::data[]

    @Test
    fun spatialJoin() {
        // tag::sjoin[]
        val located = cities.sjoin(zones, "geometry", SpatialPredicate.WITHIN)
        // city   | geometry | zone
        // Zurich | POINT…   | north
        // Geneva | POINT…   | south-west
        // Basel  | POINT…   | north
        // Bern   | POINT…   | south-west
        val everyCity = cities.sjoin(zones, "geometry", SpatialPredicate.WITHIN, how = JoinType.LEFT)
        // end::sjoin[]
        assertEquals(listOf("north", "south-west", "north", "south-west"), located.valuesOf("zone"))
        assertEquals(4, everyCity.rowCount)
    }

    @Test
    fun nearest() {
        // tag::sjoin-nearest[]
        val airports = columnStoreOf(
            "airport" to dataColumnOf("ZRH", "GVA", "BSL"),
            "geometry" to dataColumnOf(Geometry::class, listOf(
                wkt.read("POINT (8.5492 47.4582)"), wkt.read("POINT (6.1090 46.2370)"), wkt.read("POINT (7.5290 47.5900)"),
            )),
        )
        val nearestAirport = cities.sjoinNearest(airports, "geometry", distanceInto = "distance")
        // end::sjoin-nearest[]
        assertEquals(listOf("ZRH", "GVA", "BSL", "BSL"), nearestAirport.valuesOf("airport"))
    }

    @Test
    fun reproject() {
        // tag::to-crs[]
        // into the Swiss coordinates (LV95, in metres): a view, computed when first read
        val swiss = cities.toCrs("geometry", "EPSG:2056")
        val zurich = swiss.getValueAt(0, "geometry") as Point        // POINT (2683… 1247…)

        // the systems of the built-in table, or a well-known text
        val lv95 = CoordinateSystem.epsg(2056)
        println(lv95.name)                                           // CH1903+ / LV95
        // end::to-crs[]
        assertTrue(zurich.x in 2_682_000.0..2_684_000.0, "${zurich.x}")
        assertTrue(zurich.y in 1_247_000.0..1_249_000.0, "${zurich.y}")
        assertEquals("CH1903+ / LV95", lv95.name)
    }

    @Test
    fun areasAndBuffers() {
        // tag::area-buffer[]
        // geodesic areas on the WGS 84 ellipsoid, in square metres
        val withArea = zones.area("geometry", into = "m²")

        // a 5 km zone around each city: buffer in metres, so in a projected system
        val around = cities.toCrs("geometry", "EPSG:2056").buffer("geometry", 5_000.0, into = "5 km")
        // end::area-buffer[]
        val m2 = withArea.valuesOf("m²").map { it as Double }
        assertTrue(m2[0] > 1e9 && m2[1] > 1e9)
        val disc = around.getValueAt(0, "5 km") as Geometry
        assertEquals(Math.PI * 5_000.0 * 5_000.0, disc.area, 1e6)
    }

    @Test
    fun dissolveOverlayClip() {
        // tag::dissolve-overlay[]
        val country = zones.dissolve("geometry")                         // the zones united into one
        val halves = columnStoreOf(
            "half" to dataColumnOf("west", "east"),
            "geometry" to dataColumnOf(Geometry::class, listOf(
                wkt.read("POLYGON ((5 45, 7.5 45, 7.5 48, 5 48, 5 45))"),
                wkt.read("POLYGON ((7.5 45, 10 45, 10 48, 7.5 48, 7.5 45))"),
            )),
        )
        val pieces = zones.overlay(halves, "geometry", OverlayHow.INTERSECTION)   // zone × half
        val west = zones.clip("geometry", Envelope(5.0, 7.5, 45.0, 48.0))   // cut to a rectangle
        // end::dissolve-overlay[]
        assertEquals(1, country.rowCount)
        assertEquals(listOf("north" to "west", "north" to "east", "south-west" to "west", "south-west" to "east"),
            pieces.valuesOf("zone").zip(pieces.valuesOf("half")))
        assertEquals(2, west.rowCount)
    }
}
