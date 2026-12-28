/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.io.WKTReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** sjoin and buffer: the pairs and areas GeoPandas 1.2 gives, and views that follow the changes of their sources. */
class SpatialTest {
    private val wkt = WKTReader()

    private fun geometries(vararg texts: String?): DataColumn<Any?> = dataColumnOf(Geometry::class, texts.map { it?.let(wkt::read) })

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    private fun features() = columnStoreOf(
        "name" to dataColumnOf("p_in_a", "p_edge_ab", "p_out", "line_ab", "sq_in_a"),
        "geometry" to geometries("POINT (1 1)", "POINT (2 1)", "POINT (10 10)", "LINESTRING (1 1, 3 1)", "POLYGON ((0.5 0.5, 1.5 0.5, 1.5 1.5, 0.5 1.5, 0.5 0.5))"),
    )

    private fun zones() = columnStoreOf(
        "zone" to dataColumnOf("A", "B", "C"),
        "geometry" to geometries("POLYGON ((0 0, 2 0, 2 2, 0 2, 0 0))", "POLYGON ((2 0, 4 0, 4 2, 2 2, 2 0))", "POLYGON ((20 20, 21 20, 21 21, 20 21, 20 20))"),
    )

    private fun pairs(df: DataFrame<*, String, *>): List<Pair<Any?, Any?>> = values(df, "name").zip(values(df, "zone"))

    @Test
    fun predicates() {
        val f = features()
        val z = zones()
        fun join(p: SpatialPredicate) = pairs(f.sjoin(z, "geometry", p))
        assertEquals(
            listOf("p_in_a" to "A", "p_edge_ab" to "A", "p_edge_ab" to "B", "line_ab" to "A", "line_ab" to "B", "sq_in_a" to "A"),
            join(SpatialPredicate.INTERSECTS),
        )
        assertEquals(emptyList(), join(SpatialPredicate.CONTAINS))
        assertEquals(listOf("p_in_a" to "A", "sq_in_a" to "A"), join(SpatialPredicate.WITHIN))
        assertEquals(emptyList(), join(SpatialPredicate.COVERS))
        assertEquals(listOf("p_in_a" to "A", "p_edge_ab" to "A", "p_edge_ab" to "B", "sq_in_a" to "A"), join(SpatialPredicate.COVERED_BY))
        assertEquals(listOf("p_edge_ab" to "A", "p_edge_ab" to "B"), join(SpatialPredicate.TOUCHES))
        assertEquals(listOf("line_ab" to "A", "line_ab" to "B"), join(SpatialPredicate.CROSSES))
        assertEquals(emptyList(), join(SpatialPredicate.OVERLAPS))
        assertEquals(
            listOf("p_in_a" to "A", "p_in_a" to "B", "p_edge_ab" to "A", "p_edge_ab" to "B", "line_ab" to "A", "line_ab" to "B", "sq_in_a" to "A", "sq_in_a" to "B"),
            pairs(f.sjoin(z, "geometry", SpatialPredicate.DWITHIN, distance = 8.6)),
        )
        // the converse, the zones on the left
        val contains = z.sjoin(f, "geometry", SpatialPredicate.CONTAINS)
        assertEquals(listOf("A" to "p_in_a", "A" to "sq_in_a"), values(contains, "zone").zip(values(contains, "name")))
    }

    @Test
    fun keepsTheGeometryOfTheLeft() {
        val joined = features().sjoin(zones(), "geometry", SpatialPredicate.WITHIN)
        assertEquals(listOf("name", "geometry", "zone"), joined.columns().toList())
        assertEquals(listOf(wkt.read("POINT (1 1)"), wkt.read("POLYGON ((0.5 0.5, 1.5 0.5, 1.5 1.5, 0.5 1.5, 0.5 0.5))")), values(joined, "geometry"))
    }

    @Test
    fun leftRightAndFull() {
        val f = features()
        val z = zones()
        assertEquals(
            listOf("p_in_a" to "A", "p_edge_ab" to null, "p_out" to null, "line_ab" to null, "sq_in_a" to "A"),
            pairs(f.sjoin(z, "geometry", SpatialPredicate.WITHIN, how = JoinType.LEFT)),
        )
        val right = f.sjoin(z, "geometry", SpatialPredicate.WITHIN, how = JoinType.RIGHT)
        assertEquals(listOf("p_in_a" to "A", "sq_in_a" to "A", null to "B", null to "C"), pairs(right))
        // the rows of the right alone: their own geometry
        assertEquals(wkt.read("POLYGON ((20 20, 21 20, 21 21, 20 21, 20 20))"), values(right, "geometry").last())
        assertEquals(7, f.sjoin(z, "geometry", SpatialPredicate.WITHIN, how = JoinType.FULL).rowCount)
    }

    @Test
    fun geometryColumnsOfOtherNames() {
        val z = columnStoreOf("zone" to dataColumnOf("A"), "shape" to geometries("POLYGON ((0 0, 2 0, 2 2, 0 2, 0 0))"), "name" to dataColumnOf("Zone A"))
        val joined = features().sjoin(z, "geometry", SpatialPredicate.WITHIN, rightOn = "shape", onCollision = { "zone $it" })
        assertEquals(listOf("name", "geometry", "zone", "zone name"), joined.columns().toList())
        assertEquals(listOf("Zone A", "Zone A"), values(joined, "zone name"))
    }

    @Test
    fun nullAndEmptyGeometriesNeverMatch() {
        val f = columnStoreOf("name" to dataColumnOf("none", "empty", "p"), "geometry" to geometries(null, "POINT EMPTY", "POINT (1 1)"))
        assertEquals(listOf("p" to "A"), pairs(f.sjoin(zones(), "geometry")))
        assertEquals(3, f.sjoin(zones(), "geometry", how = JoinType.LEFT).rowCount)
    }

    @Test
    fun buffers() {
        val f = features()
        val areas = { df: DataFrame<*, String, *> -> values(df, "geometry").map { (it as Geometry).area } }
        val round = listOf(3.136548, 3.136548, 3.136548, 7.136548, 8.136548)
        areas(f.buffer("geometry", 1.0)).zip(round).forEach { (a, e) -> assertEquals(e, a, 1e-6) }
        val flat = listOf(0.0, 0.0, 0.0, 4.0, 8.136548)
        areas(f.buffer("geometry", 1.0, cap = BufferCap.FLAT)).zip(flat).forEach { (a, e) -> assertEquals(e, a, 1e-6) }
        val kept = f.buffer("geometry", 1.0, into = "zone of 1")
        assertEquals(listOf("name", "geometry", "zone of 1"), kept.columns().toList())
        assertEquals(values(f, "geometry"), values(kept, "geometry"))

        val radii = columnStoreOf("geometry" to geometries("POINT (0 0)", "POINT (0 0)", null), "r" to dataColumnOf(Double::class, listOf(1.0, null, 2.0)))
        val byRow = values(radii.buffer("geometry", distances = "r"), "geometry")
        assertEquals(3.136548, (byRow[0] as Geometry).area, 1e-6)
        assertNull(byRow[1])
        assertNull(byRow[2])
    }

    @Test
    fun everythingFollowsTheChangesOfItsSources() {
        val points = MutableColumnStoreDataFrame(features())
        val areas = MutableColumnStoreDataFrame(zones())
        val within = points.sjoin(areas, "geometry", SpatialPredicate.WITHIN)
        // a view of views: the points grown by 0.6, then joined with the zones they intersect
        val reach = points.buffer("geometry", 0.6).sjoin(areas, "geometry")
        var events = 0
        within.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) { events++ }
        })
        assertEquals(listOf("p_in_a" to "A", "sq_in_a" to "A"), pairs(within))
        assertEquals(listOf("A", "A", "B", "A", "B", "A", "B"), values(reach, "zone"))

        // a point moved into zone B: the join pairs it again, and the grown point reaches farther
        points.setValueAt(2, "geometry", wkt.read("POINT (3 1)"))
        assertTrue(events > 0, "the listeners of the join are told")
        assertEquals(listOf("p_in_a" to "A", "p_out" to "B", "sq_in_a" to "A"), pairs(within))
        assertEquals(listOf("p_in_a", "p_edge_ab", "p_edge_ab", "p_out", "line_ab", "line_ab", "sq_in_a", "sq_in_a"), values(reach, "name"))

        // zone C moved over the far corner of zone A: the joins see the change of the right too
        areas.setValueAt(2, "geometry", wkt.read("POLYGON ((1.2 1.2, 1.8 1.2, 1.8 1.8, 1.2 1.8, 1.2 1.2))"))
        assertTrue(("sq_in_a" to "C") in pairs(points.sjoin(areas, "geometry")))
        assertEquals(listOf("p_in_a" to "A", "p_out" to "B", "sq_in_a" to "A"), pairs(within))
        assertTrue("C" in values(reach, "zone"), "the grown points reach the moved zone C: ${values(reach, "zone")}")
    }

    @Test
    fun rejectsWhatCannotBeJoined() {
        assertFailsWith<IllegalArgumentException> { features().sjoin(zones(), "geometry", SpatialPredicate.WITHIN, distance = 1.0) }
        assertFailsWith<IllegalArgumentException> { features().sjoin(zones(), "geometry", SpatialPredicate.DWITHIN, distance = -1.0) }
        assertFailsWith<IllegalArgumentException> { features().sjoin(zones(), "missing") }
        assertFailsWith<IllegalArgumentException> { values(features().sjoin(zones(), "name", rightOn = "zone"), "name") }
        assertFailsWith<IllegalArgumentException> { features().buffer("missing", 1.0) }
    }

    // ---- sjoinNearest

    private fun places() = columnStoreOf(
        "name" to dataColumnOf("p1", "p2", "p3", "far"),
        "geometry" to geometries("POINT (1 1)", "POINT (3 1)", "POINT (2 5)", "POINT (50 50)"),
    )

    private fun stations() = columnStoreOf(
        "station" to dataColumnOf("s1", "s2", "s3"),
        "geometry" to geometries("POINT (0 0)", "POINT (4 0)", "POINT (2 7)"),
    )

    @Test
    fun nearestRows() {
        val joined = places().sjoinNearest(stations(), "geometry", distanceInto = "d")
        assertEquals(listOf("name", "geometry", "station", "d"), joined.columns().toList())
        assertEquals(listOf("s1", "s2", "s3", "s3"), values(joined, "station"))
        val d = values(joined, "d").map { it as Double }
        listOf(1.414214, 1.414214, 2.0, 64.443774).zip(d).forEach { (e, a) -> assertEquals(e, a, 1e-6) }
        assertEquals(Double::class, joined.getColumnClass("d"))

        val near = places().sjoinNearest(stations(), "geometry", how = JoinType.LEFT, maxDistance = 3.0, distanceInto = "d")
        assertEquals(listOf("s1", "s2", "s3", null), values(near, "station"))
        assertNull(values(near, "d").last())
        assertEquals(3, places().sjoinNearest(stations(), "geometry", maxDistance = 3.0).rowCount)
        assertEquals(listOf("name", "geometry", "station"), places().sjoinNearest(stations(), "geometry").columns().toList())
    }

    @Test
    fun everyRowAsNear() {
        val middle = columnStoreOf("name" to dataColumnOf("mid"), "geometry" to geometries("POINT (2 0)"))
        val joined = middle.sjoinNearest(stations(), "geometry", distanceInto = "d")
        assertEquals(listOf("s1", "s2"), values(joined, "station"))
        assertEquals(listOf(2.0, 2.0), values(joined, "d"))
    }

    @Test
    fun nearestOfPolygons() {
        // the distance between shapes, not between their envelopes nor their centres
        val l = columnStoreOf("name" to dataColumnOf("p"), "geometry" to geometries("POINT (5 5)"))
        val r = columnStoreOf(
            "shape" to dataColumnOf("ring", "dot"),
            "geometry" to geometries("POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0), (1 1, 9 1, 9 9, 1 9, 1 1))", "POINT (5 8)"),
        )
        assertEquals(listOf("dot"), values(l.sjoinNearest(r, "geometry"), "shape"))
    }

    @Test
    fun nearestFollowsTheChangesOfItsSources() {
        val stations = MutableColumnStoreDataFrame(stations())
        val joined = places().sjoinNearest(stations, "geometry", distanceInto = "d")
        assertEquals(64.443774, values(joined, "d").last() as Double, 1e-6)
        stations.setValueAt(2, "geometry", wkt.read("POINT (50 49)"))
        assertEquals(listOf("s1", "s2", "s1", "s2", "s3"), values(joined, "station"))
        assertEquals(1.0, values(joined, "d").last())
    }

    // ---- dissolve

    private fun parcels() = columnStoreOf(
        "k" to dataColumnOf("a", "a", "b", null),
        "pop" to dataColumnOf(Int::class, listOf(1, 2, 3, 4)),
        "geometry" to geometries(
            "POLYGON ((0 0, 1 0, 1 1, 0 1, 0 0))", "POLYGON ((1 0, 2 0, 2 1, 1 1, 1 0))",
            "POLYGON ((5 5, 6 5, 6 6, 5 6, 5 5))", "POLYGON ((9 9, 10 9, 10 10, 9 10, 9 9))",
        ),
    )

    @Test
    fun dissolves() {
        val d = parcels().dissolve("geometry", "k")
        assertEquals(listOf("k", "geometry", "pop"), d.columns().toList())
        assertEquals(listOf("a", "b"), values(d, "k"))
        assertEquals(listOf(1, 3), values(d, "pop"))
        val shapes = values(d, "geometry").map { it as Geometry }
        assertEquals(listOf(2.0, 1.0), shapes.map { it.area })
        assertEquals(listOf("Polygon", "Polygon"), shapes.map { it.geometryType })
        assertTrue(shapes[0].equalsTopo(wkt.read("POLYGON ((0 0, 0 1, 1 1, 2 1, 2 0, 1 0, 0 0))")))

        val sums = parcels().dissolve("geometry", "k") { sum("pop") }
        assertEquals(listOf("k", "geometry", "pop"), sums.columns().toList())
        assertEquals(listOf(3L, 3L), values(sums, "pop").map { (it as Number).toLong() })

        val all = parcels().dissolve("geometry")
        assertEquals(1, all.rowCount)
        assertEquals(4.0, (all.getValueAt(0, "geometry") as Geometry).area)
        assertEquals(listOf("geometry", "k", "pop"), all.columns().toList())
        assertEquals(1, all.getValueAt(0, "pop"))
    }

    @Test
    fun dissolvesWithinGroupsOfSeveralKeys() {
        val df = columnStoreOf(
            "a" to dataColumnOf("x", "x", "x"),
            "b" to dataColumnOf("1", "2", "1"),
            "geometry" to geometries("POINT (0 0)", "POINT (1 1)", "POINT (2 2)"),
        )
        val d = df.dissolve("geometry", "a", "b")
        assertEquals(listOf("1", "2"), values(d, "b"))
        assertEquals(listOf("MultiPoint", "Point"), values(d, "geometry").map { (it as Geometry).geometryType })
    }

    @Test
    fun dissolveFollowsTheChangesOfItsSource() {
        val editable = MutableColumnStoreDataFrame(parcels())
        val d = editable.dissolve("geometry", "k") { sum("pop") }
        assertEquals(2, d.rowCount)
        // the parcel of b moved into a: one group left, a single polygon of area 3
        editable.setValueAt(2, "k", "a")
        editable.setValueAt(2, "geometry", wkt.read("POLYGON ((2 0, 3 0, 3 1, 2 1, 2 0))"))
        assertEquals(listOf("a"), values(d, "k"))
        assertEquals(3.0, (d.getValueAt(0, "geometry") as Geometry).area)
        assertEquals("Polygon", (d.getValueAt(0, "geometry") as Geometry).geometryType)
        assertEquals(6L, (d.getValueAt(0, "pop") as Number).toLong())
        // the parcel without a key given one: a group of its own
        editable.setValueAt(3, "k", "c")
        assertEquals(listOf("a", "c"), values(d, "k"))
    }

    // ---- overlay

    private fun squaresA() = columnStoreOf("a" to dataColumnOf("a1", "a2"), "geometry" to geometries("POLYGON ((0 0, 2 0, 2 2, 0 2, 0 0))", "POLYGON ((4 0, 6 0, 6 2, 4 2, 4 0))"))
    private fun squaresB() = columnStoreOf("b" to dataColumnOf("b1", "b2"), "geometry" to geometries("POLYGON ((1 1, 3 1, 3 3, 1 3, 1 1))", "POLYGON ((6 0, 7 0, 7 1, 6 1, 6 0))"))

    private fun pieces(df: DataFrame<*, String, *>): List<Triple<Any?, Any?, Double>> {
        val b = if (df.columnIndex.contains("b")) values(df, "b") else List(df.rowCount) { null }
        return values(df, "a").indices.map { Triple(values(df, "a")[it], b[it], (values(df, "geometry")[it] as Geometry).area) }
    }

    @Test
    fun overlays() {
        val a = squaresA()
        val b = squaresB()
        val intersection = a.overlay(b, "geometry")
        assertEquals(listOf("a", "geometry", "b"), intersection.columns().toList())
        // the line where a2 touches b2 left out, as GeoPandas keeps the type of the geometries
        assertEquals(listOf(Triple<Any?, Any?, Double>("a1", "b1", 1.0)), pieces(intersection))
        assertEquals(
            listOf(Triple<Any?, Any?, Double>("a1", "b1", 1.0), Triple("a1", null, 3.0), Triple("a2", null, 4.0), Triple(null, "b1", 3.0), Triple(null, "b2", 1.0)),
            pieces(a.overlay(b, "geometry", OverlayHow.UNION)),
        )
        assertEquals(
            listOf(Triple<Any?, Any?, Double>("a1", "b1", 1.0), Triple("a1", null, 3.0), Triple("a2", null, 4.0)),
            pieces(a.overlay(b, "geometry", OverlayHow.IDENTITY)),
        )
        assertEquals(
            listOf(Triple<Any?, Any?, Double>("a1", null, 3.0), Triple("a2", null, 4.0), Triple(null, "b1", 3.0), Triple(null, "b2", 1.0)),
            pieces(a.overlay(b, "geometry", OverlayHow.SYMMETRIC_DIFFERENCE)),
        )
        val difference = a.overlay(b, "geometry", OverlayHow.DIFFERENCE)
        assertEquals(listOf("a", "geometry"), difference.columns().toList())
        assertEquals(listOf(Triple<Any?, Any?, Double>("a1", null, 3.0), Triple("a2", null, 4.0)), pieces(difference))
        // the right ones of each row of the union: their geometry in the geometry column
        assertTrue((values(a.overlay(b, "geometry", OverlayHow.UNION), "geometry").last() as Geometry).equalsTopo(wkt.read("POLYGON ((6 0, 7 0, 7 1, 6 1, 6 0))")))
    }

    @Test
    fun overlayKeepsEveryTypeIfAsked() {
        val all = squaresA().overlay(squaresB(), "geometry", keepGeomType = false)
        assertEquals(listOf("a1", "a2"), values(all, "a"))
        assertEquals(listOf("Polygon", "LineString"), values(all, "geometry").map { (it as Geometry).geometryType })
        assertTrue((values(all, "geometry")[1] as Geometry).equalsTopo(wkt.read("LINESTRING (6 0, 6 1)")))
    }

    @Test
    fun overlayFollowsTheChangesOfBoth() {
        val a = MutableColumnStoreDataFrame(squaresA())
        val b = MutableColumnStoreDataFrame(squaresB())
        val intersection = a.overlay(b, "geometry")
        assertEquals(1, intersection.rowCount)
        b.setValueAt(1, "geometry", wkt.read("POLYGON ((5 0, 7 0, 7 1, 5 1, 5 0))"))
        assertEquals(listOf(Triple<Any?, Any?, Double>("a1", "b1", 1.0), Triple("a2", "b2", 1.0)), pieces(intersection))
        a.setValueAt(0, "geometry", wkt.read("POLYGON ((10 10, 11 10, 11 11, 10 11, 10 10))"))
        assertEquals(listOf(Triple<Any?, Any?, Double>("a2", "b2", 1.0)), pieces(intersection))
    }

    // ---- clip

    private fun shapes() = columnStoreOf(
        "n" to dataColumnOf("in", "out", "line", "poly", null),
        "geometry" to geometries("POINT (1 1)", "POINT (9 9)", "LINESTRING (-1 1, 3 1)", "POLYGON ((1 1, 3 1, 3 3, 1 3, 1 1))", null),
    )

    @Test
    fun clips() {
        val clipped = shapes().clip("geometry", wkt.read("POLYGON ((0 0, 2 0, 2 2, 0 2, 0 0))"))
        assertEquals(listOf("n", "geometry"), clipped.columns().toList())
        assertEquals(listOf("in", "line", "poly"), values(clipped, "n"))
        val g = values(clipped, "geometry").map { it as Geometry }
        assertEquals(wkt.read("POINT (1 1)"), g[0])
        assertTrue(g[1].equalsTopo(wkt.read("LINESTRING (0 1, 2 1)")))
        assertTrue(g[2].equalsTopo(wkt.read("POLYGON ((1 1, 1 2, 2 2, 2 1, 1 1))")))
        assertEquals(listOf("in", "line", "poly"), values(shapes().clip("geometry", org.macrofocus.kts.geom.Envelope(0.0, 2.0, 0.0, 2.0)), "n"))
    }

    @Test
    fun clipsToTheGeometriesOfADataFrameAndFollowsBoth() {
        val mask = MutableColumnStoreDataFrame(columnStoreOf("geometry" to geometries("POLYGON ((0 0, 2 0, 2 2, 0 2, 0 0))", "POLYGON ((8 8, 10 8, 10 10, 8 10, 8 8))")))
        val source = MutableColumnStoreDataFrame(shapes())
        val clipped = source.clip("geometry", mask)
        assertEquals(listOf("in", "out", "line", "poly"), values(clipped, "n"))
        // the second part of the mask moved away: the point out is out again
        mask.setValueAt(1, "geometry", wkt.read("POLYGON ((20 20, 21 20, 21 21, 20 21, 20 20))"))
        assertEquals(listOf("in", "line", "poly"), values(clipped, "n"))
        // a shape moved into the mask
        source.setValueAt(1, "geometry", wkt.read("POINT (0.5 0.5)"))
        assertEquals(listOf("in", "out", "line", "poly"), values(clipped, "n"))
    }
}
