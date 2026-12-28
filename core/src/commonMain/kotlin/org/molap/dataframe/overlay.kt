/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.macrofocus.kts.geom.Envelope
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.GeometryCollection
import org.macrofocus.kts.geom.GeometryFactory
import org.macrofocus.kts.geom.prep.PreparedGeometry
import org.macrofocus.kts.geom.prep.PreparedGeometryFactory
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * The rows whose geometry (JTS) in [column] intersects the [mask], their geometry cut to it, as GeoPandas' `clip`: the
 * other rows (and those without a geometry) left out, the other columns as they are. A view: it clips again after any
 * change of the data frame.
 */
fun <C> DataFrame<*, C, *>.clip(column: C, mask: Geometry): DataFrame<Int, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    return RecomputedDataFrame(listOf(this)) { clipped(this, column, mask) }
}

/** [clip] to the rectangle of the [envelope] (GeoPandas' clip to a bounding box). */
fun <C> DataFrame<*, C, *>.clip(column: C, envelope: Envelope): DataFrame<Int, C, Any?> = clip(column, GeometryFactory().toGeometry(envelope))

/**
 * [clip] to the union of the geometries of the column [maskOn] of the data frame [mask] (GeoPandas' clip to a
 * GeoDataFrame). A view: it clips again after any change of either.
 */
fun <C> DataFrame<*, C, *>.clip(column: C, mask: DataFrame<*, C, *>, maskOn: C = column): DataFrame<Int, C, Any?> {
    require(columnIndex.contains(column)) { "No column $column" }
    require(mask.columnIndex.contains(maskOn)) { "No column $maskOn in the mask" }
    return RecomputedDataFrame(listOf(this, mask)) { clipped(this, column, union(geometriesOf(mask, maskOn))) }
}

private fun <C> clipped(df: DataFrame<*, C, *>, column: C, mask: Geometry?): ColumnStoreDataFrame<Int, C> {
    val geometries = geometriesOf(df, column)
    val kept = IntArrayList(geometries.size)
    val cut = ArrayList<Geometry>()
    if (mask != null && !mask.isEmpty) {
        // the rows in chunks (in parallel on the JVM), each chunk with the mask prepared for itself: a prepared geometry
        // takes its lock at each test
        val parts = arrayOfNulls<Geometry>(geometries.size)
        inChunks(geometries.size) { from, to ->
            val prepared = PreparedGeometryFactory.prepare(mask)
            for (i in from until to) {
                val g = geometries[i] ?: continue
                if (g.isEmpty || !prepared.intersects(g)) continue
                // inside the mask, the geometry as it is; across its border, the part inside
                parts[i] = (if (prepared.covers(g)) g else g.intersection(mask)).takeIf { !it.isEmpty }
            }
        }
        for (i in parts.indices) parts[i]?.let { kept.add(i); cut += it }
    }
    val rows = kept.toIntArray()
    val columns = df.columns().map { c ->
        c to if (c == column) dataColumnOf(Geometry::class, cut) else valuesAt(df, c, rows)
    }
    return columnStoreOf(*columns.toTypedArray())
}

/**
 * How [overlay] combines the geometries of two data frames, as GeoPandas' `how`.
 *
 * @author Luc Girardin
 */
enum class OverlayHow {
    /** The parts where a geometry of each overlaps: the columns of both. */
    INTERSECTION,

    /** The intersection, then the parts of each data frame that overlap nothing of the other ([SYMMETRIC_DIFFERENCE]). */
    UNION,

    /** The intersection, then the parts of this data frame that overlap nothing of the other ([DIFFERENCE]). */
    IDENTITY,

    /** The parts of each data frame that overlap nothing of the other, with the columns of their own. */
    SYMMETRIC_DIFFERENCE,

    /** The parts of this data frame that overlap nothing of the other: its own columns only. */
    DIFFERENCE,
}

/**
 * The geometries (JTS) of the column [on] of this data frame and of [rightOn] of the [other] cut by one another, as
 * GeoPandas' `overlay`: as [how] says, the pieces of the intersection (a row per pair of overlapping geometries, the
 * columns of both), of this data frame outside the other, and of the other outside this one (the columns of the other
 * side null), in that order. Each piece in the geometry column of this data frame; the geometry column of the [other]
 * left out, [onCollision] renaming its other columns found in both. With [keepGeomType], as GeoPandas by default, a
 * piece keeps only the parts of the dimension of the geometry it comes from (no line where two polygons touch), and is
 * left out if none. A view: it cuts again after any change of either.
 */
fun <C> DataFrame<*, C, *>.overlay(
    other: DataFrame<*, C, *>,
    on: C,
    how: OverlayHow = OverlayHow.INTERSECTION,
    keepGeomType: Boolean = true,
    rightOn: C = on,
    onCollision: (C) -> C = { throw IllegalArgumentException("Column $it is in both data frames: pass onCollision to rename it") },
): DataFrame<Int, C, Any?> {
    require(columnIndex.contains(on)) { "No column $on" }
    require(other.columnIndex.contains(rightOn)) { "No column $rightOn in the other data frame" }
    // the columns, known now: those of this data frame, then the others of the other (renamed if in both)
    val keys = columns().toMutableList()
    val fromRight = LinkedHashMap<C, C>()
    if (how != OverlayHow.DIFFERENCE) {
        for (column in other.columns()) {
            if (column == rightOn) continue
            val key = if (column in keys) onCollision(column) else column
            require(key !in keys) { "Column $key is in both data frames" }
            keys += key
            fromRight[key] = column
        }
    }
    val left = this
    return RecomputedDataFrame(listOf(left, other)) { overlaid(left, other, on, rightOn, how, keepGeomType, keys, fromRight) }
}

private fun <C> overlaid(
    left: DataFrame<*, C, *>,
    right: DataFrame<*, C, *>,
    on: C,
    rightOn: C,
    how: OverlayHow,
    keepGeomType: Boolean,
    keys: List<C>,
    fromRight: Map<C, C>,
): ColumnStoreDataFrame<Int, C> {
    val lefts = geometriesOf(left, on)
    val rights = geometriesOf(right, rightOn)
    // a grid of the envelopes of the right, queried without a lock by the rows of the left in parallel
    val tree = GridIndex(Array(rights.size) { j -> rights[j]?.takeIf { !it.isEmpty }?.envelopeInternal })

    // the pairs of overlapping geometries, the left ones in order and for each the right ones in order
    val none = IntArray(0)
    val partners = Array(lefts.size) { none }
    inChunks(lefts.size, 64) { from, to ->
        val candidates = IntArrayList(16)
        for (i in from until to) {
            val g = lefts[i] ?: continue
            if (g.isEmpty) continue
            candidates.clear()
            tree.query(g.envelopeInternal, candidates)
            if (candidates.size == 0) continue
            val prepared: PreparedGeometry = PreparedGeometryFactory.prepare(g)
            val matched = IntArrayList(candidates.size)
            for (k in 0 until candidates.size) { val j = candidates[k]; if (prepared.intersects(rights[j]!!)) matched.add(j) }
            partners[i] = matched.toIntArray().also { it.sort() }
        }
    }
    val rightPartners = Array(rights.size) { IntArrayList(2) }
    for (i in lefts.indices) for (j in partners[i]) rightPartners[j].add(i)

    // the pieces of each row cut in parallel (on the JVM), then gathered in order
    fun kept(g: Geometry, source: Geometry): Geometry? =
        (if (keepGeomType) ofDimension(g, source.dimension) else g).takeIf { it != null && !it.isEmpty }
    val leftRows = IntArrayList(lefts.size)
    val rightRows = IntArrayList(lefts.size)
    val pieces = ArrayList<Geometry>()
    fun gather(i: Int, j: Int, piece: Geometry?) {
        if (piece == null) return
        leftRows.add(i)
        rightRows.add(j)
        pieces += piece
    }
    val intersection = how == OverlayHow.INTERSECTION || how == OverlayHow.UNION || how == OverlayHow.IDENTITY
    val leftOutside = how != OverlayHow.INTERSECTION
    val rightOutside = how == OverlayHow.UNION || how == OverlayHow.SYMMETRIC_DIFFERENCE
    if (intersection) {
        val cut = arrayOfNulls<Array<Geometry?>>(lefts.size)
        inChunks(lefts.size, 64) { from, to ->
            for (i in from until to) {
                val g = lefts[i] ?: continue
                cut[i] = Array(partners[i].size) { k -> kept(g.intersection(rights[partners[i][k]]!!), g) }
            }
        }
        for (i in lefts.indices) cut[i]?.forEachIndexed { k, piece -> gather(i, partners[i][k], piece) }
    }
    if (leftOutside) {
        val outside = outsideOf(lefts) { i -> partners[i].map { rights[it] }.toTypedArray() }
        for (i in lefts.indices) gather(i, -1, outside[i]?.let { kept(it, lefts[i]!!) })
    }
    if (rightOutside) {
        val outside = outsideOf(rights) { j -> rightPartners[j].toIntArray().map { lefts[it] }.toTypedArray() }
        for (j in rights.indices) gather(-1, j, outside[j]?.let { kept(it, rights[j]!!) })
    }

    val l = leftRows.toIntArray()
    val r = rightRows.toIntArray()
    val columns = keys.map { key ->
        val original = fromRight[key]
        key to when {
            key == on -> dataColumnOf(Geometry::class, pieces)
            original != null -> valuesAt(right, original, r)
            else -> valuesAt(left, key, l)
        }
    }
    return columnStoreOf(*columns.toTypedArray())
}

/** Each geometry less the union of the [others] it overlaps (the geometry itself if none), null if none; in parallel on the JVM. */
private fun outsideOf(geometries: Array<Geometry?>, others: (Int) -> Array<Geometry?>): Array<Geometry?> {
    val outside = arrayOfNulls<Geometry>(geometries.size)
    inChunks(geometries.size, 64) { from, to ->
        for (i in from until to) {
            val g = geometries[i] ?: continue
            if (g.isEmpty) continue
            val o = others(i)
            outside[i] = if (o.isEmpty()) g else g.difference(union(o))
        }
    }
    return outside
}

/** The parts of [g] of the [dimension] (0 points, 1 lines, 2 polygons), null if none. */
private fun ofDimension(g: Geometry, dimension: Int): Geometry? {
    val parts = ArrayList<Geometry>()
    fun collect(x: Geometry) {
        if (x is GeometryCollection) for (k in 0 until x.numGeometries) collect(x.getGeometryN(k))
        else if (!x.isEmpty && x.dimension == dimension) parts += x
    }
    collect(g)
    return when (parts.size) {
        0 -> null
        1 -> parts[0]
        else -> g.factory.buildGeometry(parts)
    }
}

/** The values of a [column] at the row [addresses] (-1: null), as a column of its class. */
private fun <C> valuesAt(df: DataFrame<*, C, *>, column: C, addresses: IntArray): DataColumn<*> {
    val slice = df.columnSlice(column) ?: ColumnSlice(dataColumnOf(df.getColumnClass(column), df.readValues(column).toList()), null)
    return slice.remap(addresses).toDataColumn()
}

/**
 * A view whose rows and values are those [compute] gives from the [sources], computed when first needed and again after
 * any change of any of them: for operations whose result depends on all their values at once (overlay, clip).
 *
 * @author Luc Girardin
 */
internal class RecomputedDataFrame<C>(
    sources: List<DataFrame<*, *, *>>,
    private val compute: () -> ColumnStoreDataFrame<Int, C>,
) : DerivedDataFrame<Int, C, ColumnStoreDataFrame<Int, C>>(sources), ColumnarDataFrame<C>, SlicedDataFrame<C> {
    override val holdsValues: Boolean get() = true

    override fun computeLayout(): ColumnStoreDataFrame<Int, C> = compute()

    override val rowIndex: UniqueIndex<Int> get() = layout.rowIndex
    override val columnIndex: UniqueIndex<C> get() = layout.columnIndex
    override fun getRowClass(row: Int): KClass<*>? = Any::class
    override fun getColumnClass(column: C): KClass<*> = layout.getColumnClass(column)
    override fun getColumnName(column: C): String? = layout.getColumnName(column)
    override fun getValueAt(row: Int, column: C): Any? = layout.getValueAt(row, column)
    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean = layout.readColumn(column, from, to, into)
    override fun readDoubles(column: C, from: Int, to: Int, into: DoubleArray): Boolean = layout.readDoubles(column, from, to, into)
    override fun columnSlice(column: C): ColumnSlice? = layout.columnSlice(column)
}
