/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.macrofocus.kts.geom.Coordinate
import org.macrofocus.kts.geom.Envelope
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.GeometryFactory
import org.molap.geometry.CoordinateSystem
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The spatial operations over enough rows to be computed in chunks (in parallel on the JVM, one after the other
 * elsewhere): the same rows, in the same order, as computed one by one.
 */
class SpatialParallelTest {
    private val factory = GeometryFactory()
    private val random = Random(2026)

    /** 3,000 squares of 1 to 4 units, some overlapping, over 0..300 × 0..300; and 20,000 points. */
    private val squares: List<Geometry> = List(3000) {
        val x = random.nextDouble(0.0, 300.0)
        val y = random.nextDouble(0.0, 300.0)
        val s = random.nextDouble(1.0, 4.0)
        factory.toGeometry(Envelope(x, x + s, y, y + s))
    }
    private val points: List<Geometry> = List(20000) { factory.createPoint(Coordinate(random.nextDouble(0.0, 300.0), random.nextDouble(0.0, 300.0))) }

    private fun frame(name: String, geometries: List<Geometry>) =
        columnStoreOf("id" to dataColumnOf(Int::class, geometries.indices.toList()), name to dataColumnOf(Geometry::class, geometries))

    @Test
    fun spatialJoins() {
        val joined = frame("geometry", points).sjoin(frame("geometry", squares), "geometry", SpatialPredicate.WITHIN, onCollision = { "square $it" })
        val expected = points.indices.flatMap { i -> squares.indices.filter { j -> squares[j].contains(points[i]) }.map { j -> i to j } }
        assertTrue(expected.size > 1000, "${expected.size} pairs")
        assertEquals(expected, joined.readValues("id").toList().zip(joined.readValues("square id").toList()))
    }

    @Test
    fun nearestJoins() {
        val some = points.take(4000)
        val joined = frame("geometry", some).sjoinNearest(frame("geometry", squares), "geometry", distanceInto = "d", onCollision = { "square $it" })
        val expected = some.indices.flatMap { i ->
            val distances = squares.map { it.distance(some[i]) }
            val d = distances.min()
            squares.indices.filter { distances[it] == d }.map { j -> Triple(i, j, d) }
        }
        val actual = joined.readValues("id").toList().indices.map { r ->
            Triple(joined.getValueAt(r, "id"), joined.getValueAt(r, "square id"), joined.getValueAt(r, "d"))
        }
        val first = expected.indices.firstOrNull { it >= actual.size || expected[it] != actual[it] }
        assertEquals(null, first, "first difference at $first: expected ${first?.let { expected.subList(maxOf(0, it - 2), minOf(expected.size, it + 3)) }}, " +
            "got ${first?.let { actual.subList(maxOf(0, it - 2), minOf(actual.size, it + 3)) }} (${expected.size} against ${actual.size})")
    }

    @Test
    fun buffersAndReprojections() {
        val buffered = frame("geometry", squares).buffer("geometry", 0.5).readValues("geometry").toList()
        assertEquals(squares.map { it.buffer(0.5, 16, 1).area }, buffered.map { (it as Geometry).area })
        // squares of degrees around Switzerland, into LV95
        val lonLat = squares.map { g -> g.copy().also { c -> c.apply(object : org.macrofocus.kts.geom.CoordinateFilter {
            override fun filter(coord: Coordinate?) { coord!!.x = 6 + coord.x / 100; coord.y = 46 + coord.y / 300 }
        }); c.geometryChanged() } }
        val lv95 = CoordinateSystem.epsg(2056)
        val projected = frame("geometry", lonLat).toCrs("geometry", lv95).readValues("geometry").toList()
        assertEquals(lonLat.map { reproject(it, CoordinateSystem.WGS84_DEGREES, lv95).coordinates!!.toList() }, projected.map { (it as Geometry).coordinates!!.toList() })
    }

    @Test
    fun dissolves() {
        // 300 groups of 10 squares: each group's union as its squares united one after the other
        val df = columnStoreOf("group" to dataColumnOf(Int::class, squares.indices.map { it / 10 }), "geometry" to dataColumnOf(Geometry::class, squares))
        val dissolved = df.dissolve("geometry", "group")
        assertEquals(300, dissolved.rowCount)
        val expected = squares.chunked(10).map { group -> group.reduce { a, b -> a.union(b) }.area }
        val actual = dissolved.readValues("geometry").toList().map { (it as Geometry).area }
        for (g in expected.indices) assertEquals(expected[g], actual[g], 1e-9, "group $g")
    }

    @Test
    fun overlaysAndClips() {
        // 3,000 squares against a grid of 30 × 30 cells of 10 units: a row a piece, in the order of the rows
        val cells = List(900) { k -> factory.toGeometry(Envelope(k % 30 * 10.0, k % 30 * 10.0 + 10, k / 30 * 10.0, k / 30 * 10.0 + 10)) }
        val grid = columnStoreOf("cell" to dataColumnOf(Int::class, cells.indices.toList()), "geometry" to dataColumnOf(Geometry::class, cells))
        val union = frame("geometry", squares).overlay(grid, "geometry", OverlayHow.UNION)
        val expected = ArrayList<Triple<Int?, Int?, Double>>()
        for (i in squares.indices) for (j in cells.indices) {
            if (!squares[i].intersects(cells[j])) continue
            val piece = squares[i].intersection(cells[j])
            if (piece.dimension == 2 && !piece.isEmpty) expected += Triple(i, j, piece.area)
        }
        // then the parts of the squares outside the cells (beyond 300), and those of the cells outside the squares
        fun outside(g: Geometry, others: List<Geometry>): Geometry? {
            val near = others.filter { it.intersects(g) }
            val part = if (near.isEmpty()) g else g.difference(near.reduce { x, y -> x.union(y) })
            return part.takeIf { !it.isEmpty && it.dimension == 2 }
        }
        for (i in squares.indices) outside(squares[i], cells)?.let { expected += Triple(i, null, it.area) }
        for (j in cells.indices) outside(cells[j], squares)?.let { expected += Triple(null, j, it.area) }
        assertTrue(expected.size > 3000, "${expected.size} pieces")
        val actual = (0 until union.rowCount).map { r ->
            Triple(union.getValueAt(r, "id") as Int?, union.getValueAt(r, "cell") as Int?, (union.getValueAt(r, "geometry") as Geometry).area)
        }
        assertEquals(expected.size, actual.size)
        for (k in expected.indices) {
            assertEquals(expected[k].first, actual[k].first, "piece $k")
            assertEquals(expected[k].second, actual[k].second, "piece $k")
            assertEquals(expected[k].third, actual[k].third, 1e-6, "piece $k")
        }

        val mask = factory.toGeometry(Envelope(50.0, 250.0, 80.0, 220.0))
        val clipped = frame("geometry", squares).clip("geometry", mask)
        val inside = squares.indices.filter { squares[it].intersects(mask) && !squares[it].intersection(mask).isEmpty }
        assertEquals(inside, clipped.readValues("id").toList())
        assertEquals(inside.map { squares[it].intersection(mask).area }, clipped.readValues("geometry").toList().map { (it as Geometry).area })
    }
}
