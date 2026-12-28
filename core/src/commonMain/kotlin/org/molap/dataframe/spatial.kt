/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.macrofocus.kts.algorithm.locate.SimplePointInAreaLocator
import org.macrofocus.kts.geom.Envelope
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.Location
import org.macrofocus.kts.geom.Point
import org.macrofocus.kts.geom.Polygonal
import org.macrofocus.kts.geom.prep.PreparedGeometry
import org.macrofocus.kts.geom.prep.PreparedGeometryFactory
import org.macrofocus.kts.operation.union.UnaryUnionOp
import kotlin.math.sqrt

/**
 * The end of a buffered line: round (the default), flat (cut at its end) or square (extended by the distance).
 *
 * @author Luc Girardin
 */
enum class BufferCap(internal val style: Int) { ROUND(1), FLAT(2), SQUARE(3) }

/**
 * A column [into] (the [column] itself by default) added or replaced with the geometries of the [column] (JTS) grown by
 * [distance] (shrunk if negative), as GeoPandas' `buffer`: a circle around a point, a band around a line, a larger
 * polygon around a polygon, in the units of the coordinates; [quadrantSegments] segments per quarter circle (16, as
 * Shapely 2 and so GeoPandas, where JTS takes 8), [cap] the ends of lines. Null where the geometry is null. Computed
 * when first read, and again after any change of the data frame.
 */
fun <R, C> DataFrame<R, C, *>.buffer(
    column: C,
    distance: Double,
    into: C = column,
    quadrantSegments: Int = 16,
    cap: BufferCap = BufferCap.ROUND,
): DataFrame<R, C, Any?> = buffered(this, column, into, quadrantSegments, cap, null, distance)

/** [buffer] by the number of the column [distances] in each row (no buffer where it is null or NaN: null). */
fun <R, C> DataFrame<R, C, *>.buffer(
    column: C,
    distances: C,
    into: C = column,
    quadrantSegments: Int = 16,
    cap: BufferCap = BufferCap.ROUND,
): DataFrame<R, C, Any?> {
    require(columnIndex.contains(distances)) { "No column $distances" }
    return buffered(this, column, into, quadrantSegments, cap, distances, 0.0)
}

private fun <R, C> buffered(
    dataFrame: DataFrame<R, C, *>,
    column: C,
    into: C,
    quadrantSegments: Int,
    cap: BufferCap,
    distances: C?,
    constant: Double,
): DataFrame<R, C, Any?> {
    require(dataFrame.columnIndex.contains(column)) { "No column $column" }
    require(quadrantSegments >= 1) { "At least one segment per quarter circle: $quadrantSegments" }
    return dataFrame.withComputedColumn(into, Geometry::class) { df ->
        val geometries = geometriesOf(df, column)
        val d = distances?.let { df.doublesOf(it).first }
        val result = arrayOfNulls<Any?>(geometries.size)
        // each row by itself: in parallel on the JVM
        inChunks(geometries.size, 64) { from, to ->
            for (i in from until to) {
                val g = geometries[i] ?: continue
                val distance = d?.get(i) ?: constant
                if (!distance.isNaN()) result[i] = g.buffer(distance, quadrantSegments, cap.style)
            }
        }
        ObjectColumn<Geometry>(result, Geometry::class)
    }
}

/** The geometries of a column, null where none; fails on a value that is not a geometry. */
internal fun <C> geometriesOf(df: DataFrame<*, C, *>, column: C): Array<Geometry?> {
    val values = df.readValues(column).toList()
    return Array(values.size) { i ->
        when (val v = values[i]) {
            null -> null
            is Geometry -> v
            else -> throw IllegalArgumentException("Not a geometry in $column: $v (${v::class.simpleName})")
        }
    }
}

/**
 * How the geometry of a row of the left (L) relates to one of the right (R) for [sjoin] to pair them, as GeoPandas'
 * `predicate`: L intersects R, L contains R, L is within R, and so on; [DWITHIN], L within the distance of R.
 *
 * @author Luc Girardin
 */
enum class SpatialPredicate { INTERSECTS, CONTAINS, WITHIN, COVERS, COVERED_BY, TOUCHES, CROSSES, OVERLAPS, DWITHIN }

/**
 * The rows of this data frame with the rows of the [other] whose geometry (JTS) in [rightOn] relates to theirs in [on]
 * as the [predicate] says, as GeoPandas' `sjoin`: `points.sjoin(cantons, "geometry", SpatialPredicate.WITHIN)`. A row
 * is repeated for each row of the [other] it relates to, those in their order; [how] [JoinType.INNER] keeps only the
 * rows that relate to some row, [JoinType.LEFT] the others too (the columns of the [other] null), [JoinType.RIGHT] and
 * [JoinType.FULL] also the rows of the [other] that relate to none (their geometry in [on], the other columns of this
 * data frame null). The geometry column of the [other] is left out; [onCollision] renames the others found in both.
 * [distance] is that of [SpatialPredicate.DWITHIN]. The candidates are found through a grid of the envelopes of the [other], and
 * tested on its geometries prepared once. A view: it joins again after any change of either.
 */
fun <C> DataFrame<*, C, *>.sjoin(
    other: DataFrame<*, C, *>,
    on: C,
    predicate: SpatialPredicate = SpatialPredicate.INTERSECTS,
    how: JoinType = JoinType.INNER,
    distance: Double = 0.0,
    rightOn: C = on,
    onCollision: (C) -> C = ::spatialCollision,
): DataFrame<Int, C, Any?> {
    require(distance >= 0) { "The distance must be at least 0: $distance" }
    require(predicate == SpatialPredicate.DWITHIN || distance == 0.0) { "A distance is only for SpatialPredicate.DWITHIN" }
    return joinOnGeometries(this, other, on, rightOn, how, onCollision, SpatialMatch(on, rightOn, predicate, distance), null)
}

private fun <C> spatialCollision(column: C): C =
    throw IllegalArgumentException("Column $column is in both data frames: pass onCollision to rename it")

/**
 * For each row of the left, the rows of the right its geometry is paired with, in order, and their distances if kept.
 *
 * @author Luc Girardin
 */
internal class GeometryPairs(val matches: Array<IntArray>, val distances: Array<DoubleArray>? = null)

/**
 * How the join view of [sjoin] and [sjoinNearest] pairs the rows by their geometries.
 *
 * @author Luc Girardin
 */
internal interface GeometryMatch<C> {
    fun match(left: DataFrame<*, C, *>, right: DataFrame<*, C, *>): GeometryPairs
}

/**
 * For each row of the left, the rows of the right whose geometry relates to its own by the [predicate], in order.
 *
 * @author Luc Girardin
 */
internal class SpatialMatch<C>(
    private val leftOn: C,
    private val rightOn: C,
    private val predicate: SpatialPredicate,
    private val distance: Double,
) : GeometryMatch<C> {
    override fun match(left: DataFrame<*, C, *>, right: DataFrame<*, C, *>): GeometryPairs = GeometryPairs(pairs(left, right))

    private fun pairs(left: DataFrame<*, C, *>, right: DataFrame<*, C, *>): Array<IntArray> {
        val lefts = geometriesOf(left, leftOn)
        val rights = geometriesOf(right, rightOn)
        // a grid of the envelopes of the right (their queries take no lock, unlike those of an STRtree, which builds
        // itself at each, synchronized), so that the rows of the left look into it in parallel
        val tree = GridIndex(Array(rights.size) { j -> rights[j]?.takeIf { !it.isEmpty }?.envelopeInternal })
        val empty = IntArray(0)
        if (tree.size == 0) return Array(lefts.size) { empty }
        // the geometries of the right (tested again and again) prepared before the rows of the left are matched, in
        // parallel on the JVM
        val prepared = Array(rights.size) { j -> rights[j]?.takeIf { !it.isEmpty }?.let { PreparedGeometryFactory.prepare(it) } }
        fun prepared(j: Int) = prepared[j]!!
        val matches = arrayOfNulls<IntArray>(lefts.size)
        inChunks(lefts.size) { from, to -> for (i in from until to) matches[i] = matchesOf(lefts[i], tree, rights, ::prepared, empty) }
        @Suppress("UNCHECKED_CAST")
        return matches as Array<IntArray>
    }

    private companion object {
        const val FEW_VERTICES = 64
    }

    private fun matchesOf(g: Geometry?, tree: GridIndex, rights: Array<Geometry?>, prepared: (Int) -> PreparedGeometry, empty: IntArray): IntArray {
        if (g == null || g.isEmpty) return empty
        val search = if (predicate == SpatialPredicate.DWITHIN) Envelope(g.envelopeInternal).apply { expandBy(distance) } else g.envelopeInternal
        val candidates = IntArrayList(4)
        tree.query(search, candidates)
        val matched = IntArrayList(candidates.size)
        // a point within or on a polygon of few vertices: crossings of a ray counted, rather than an index of the
        // polygon's edges built for the few points it holds (the same answer as the prepared polygon's)
        val point = (g as? Point)?.coordinate?.takeIf { predicate == SpatialPredicate.WITHIN || predicate == SpatialPredicate.INTERSECTS }
        for (k in 0 until candidates.size) {
            val j = candidates[k]
            val r = rights[j]!!
            if (point != null && r is Polygonal && r.numPoints <= FEW_VERTICES) {
                val location = SimplePointInAreaLocator.locate(point, r)
                if (if (predicate == SpatialPredicate.WITHIN) location == Location.INTERIOR else location != Location.EXTERIOR) matched.add(j)
                continue
            }
            // the predicate of L to R, asked of the prepared R: its converse
            val related = when (predicate) {
                SpatialPredicate.INTERSECTS -> prepared(j).intersects(g)
                SpatialPredicate.CONTAINS -> prepared(j).within(g)
                SpatialPredicate.WITHIN -> prepared(j).contains(g)
                SpatialPredicate.COVERS -> prepared(j).coveredBy(g)
                SpatialPredicate.COVERED_BY -> prepared(j).covers(g)
                SpatialPredicate.TOUCHES -> prepared(j).touches(g)
                SpatialPredicate.CROSSES -> g.crosses(rights[j]!!)
                SpatialPredicate.OVERLAPS -> prepared(j).overlaps(g)
                SpatialPredicate.DWITHIN -> g.isWithinDistance(rights[j]!!, distance)
            }
            if (related) matched.add(j)
        }
        return matched.toIntArray().also { it.sort() }
    }
}

/**
 * The rows of this data frame with the rows of the [other] whose geometry (JTS) in [rightOn] is the nearest to theirs
 * in [on], as GeoPandas' `sjoin_nearest`: each row with all the rows of the [other] at the same smallest distance (in
 * their order), none farther than [maxDistance] if given. [how] [JoinType.INNER] keeps only the rows with a nearest
 * row, [JoinType.LEFT] the others too, [JoinType.RIGHT] and [JoinType.FULL] also the rows of the [other] nearest to none.
 * [distanceInto], if given, is a column added at the end with the distance of each pair (null where unpaired). The
 * geometry column of the [other] is left out; [onCollision] renames the others found in both. The nearest rows are
 * found through a grid of the envelopes of the [other], in boxes growing around each geometry. A view: it joins again after any change of either.
 */
fun <C> DataFrame<*, C, *>.sjoinNearest(
    other: DataFrame<*, C, *>,
    on: C,
    how: JoinType = JoinType.INNER,
    maxDistance: Double? = null,
    distanceInto: C? = null,
    rightOn: C = on,
    onCollision: (C) -> C = ::spatialCollision,
): DataFrame<Int, C, Any?> {
    require(maxDistance == null || maxDistance >= 0) { "The largest distance must be at least 0: $maxDistance" }
    return joinOnGeometries(this, other, on, rightOn, how, onCollision, NearestMatch(on, rightOn, maxDistance, distanceInto != null), distanceInto)
}

/**
 * For each row of the left, the rows of the right whose geometries are the nearest to its own, and their distance.
 *
 * @author Luc Girardin
 */
internal class NearestMatch<C>(
    private val leftOn: C,
    private val rightOn: C,
    private val maxDistance: Double?,
    private val keepDistances: Boolean,
) : GeometryMatch<C> {
    override fun match(left: DataFrame<*, C, *>, right: DataFrame<*, C, *>): GeometryPairs {
        val lefts = geometriesOf(left, leftOn)
        val rights = geometriesOf(right, rightOn)
        // a grid of the envelopes of the right, queried without a lock (unlike an STRtree) by the rows of the left in parallel
        val extent = Envelope()
        val tree = GridIndex(Array(rights.size) { j -> rights[j]?.takeIf { !it.isEmpty }?.envelopeInternal?.also { extent.expandToInclude(it) } })
        val count = tree.size
        val empty = IntArray(0)
        val none = DoubleArray(0)
        val distances = arrayOfNulls<DoubleArray>(lefts.size)
        val matches = arrayOfNulls<IntArray>(lefts.size)
        if (count == 0) {
            lefts.indices.forEach { matches[it] = empty; distances[it] = none }
        } else {
            // the first box: about the spacing of the shapes of the right
            var spacing = sqrt(extent.width * extent.height / count)
            if (!(spacing > 0)) spacing = maxOf(extent.width, extent.height) / count
            if (!(spacing > 0)) spacing = 1.0
            inChunks(lefts.size, 64) { from, to ->
                for (i in from until to) matches[i] = nearestOf(i, lefts[i], tree, rights, count, spacing, distances, empty, none)
            }
        }
        @Suppress("UNCHECKED_CAST")
        return GeometryPairs(matches as Array<IntArray>, if (keepDistances) distances as Array<DoubleArray> else null)
    }

    /**
     * The rows of the right nearest to [g]: the shapes whose envelopes are within a box around its own, measured in
     * the order of the distances of their envelopes (none nearer than its envelope), until an envelope is farther than
     * the nearest shape; done when the nearest is within the box (every shape as near then in it), else again with a
     * box 4 times as wide (or all the shapes in it).
     */
    private fun nearestOf(
        i: Int, g: Geometry?, tree: GridIndex, rights: Array<Geometry?>, count: Int, spacing: Double,
        distances: Array<DoubleArray?>, empty: IntArray, none: DoubleArray,
    ): IntArray {
        distances[i] = none
        if (g == null || g.isEmpty) return empty
        val envelope = g.envelopeInternal
        val candidates = IntArrayList(16)
        var reach = if (maxDistance != null) minOf(spacing, maxDistance) else spacing
        while (true) {
            candidates.clear()
            val m = reach + margin(reach)
            tree.query(envelope.minX - m, envelope.maxX + m, envelope.minY - m, envelope.maxY + m, candidates)
            val n = candidates.size
            // the candidates by the distances of their envelopes (insertion sort: a few of them)
            val order = IntArray(n) { candidates[it] }
            val near = DoubleArray(n) { envelope.distance(rights[order[it]]!!.envelopeInternal) }
            for (a in 1 until n) {
                val o = order[a]; val e = near[a]
                var b = a - 1
                while (b >= 0 && near[b] > e) { order[b + 1] = order[b]; near[b + 1] = near[b]; b-- }
                order[b + 1] = o; near[b + 1] = e
            }
            var best = Double.POSITIVE_INFINITY
            val tied = IntArrayList(2)
            for (k in 0 until n) {
                if (near[k] > best + margin(best)) break
                val d = g.distance(rights[order[k]]!!)
                if (d < best) { best = d; tied.clear(); tied.add(order[k]) } else if (d == best) tied.add(order[k])
            }
            // the box grown with a margin of rounding (by d exactly, it may stop an ulp short of a shape at d)
            val sure = best <= reach || n == count
            if (sure || (maxDistance != null && reach >= maxDistance)) {
                if (tied.size == 0 || (maxDistance != null && best > maxDistance)) return empty
                val rows = tied.toIntArray().also { it.sort() }
                distances[i] = DoubleArray(rows.size) { best }
                return rows
            }
            reach = if (maxDistance != null) minOf(4 * reach, maxDistance) else 4 * reach
        }
    }

    private fun margin(d: Double) = maxOf(1e-9 * d, 1e-12)
}

/**
 * The rows grouped by the values of the columns [by] (all the rows in one if none, rows with a null in them left out),
 * the geometries (JTS) of the column [geometry] of each group united into one, as GeoPandas' `dissolve`: the keys, the
 * united geometry, then what the [aggregations] ask for, by default the first value of each other column. The groups in
 * the order of their keys. A view: it groups and unites again after any change of the data frame.
 */
fun <C> DataFrame<*, C, *>.dissolve(
    geometry: C,
    vararg by: C,
    aggregations: (GroupAggregations<C>.() -> Unit)? = null,
): DataFrame<Int, C, Any?> {
    require(columnIndex.contains(geometry)) { "No column $geometry" }
    val keys = by.asList()
    val source = if (keys.isEmpty()) this else dropNulls(*by)
    val others = columns().filter { it != geometry && it !in keys }
    return GroupBy(source, keys, GroupOrder.KEYS).aggregate {
        // the unions of the groups, each by itself: in parallel on the JVM
        custom(geometry, Geometry::class, parallel = true) { group -> union(geometriesOf(group, geometry)) }
        if (aggregations != null) aggregations() else others.forEach { first(it) }
    }
}

/** The union of the geometries, null if there are none. */
internal fun union(geometries: Array<Geometry?>): Geometry? {
    val present = geometries.filterNotNull().filter { !it.isEmpty }
    return if (present.isEmpty()) null else UnaryUnionOp.union(present)
}
