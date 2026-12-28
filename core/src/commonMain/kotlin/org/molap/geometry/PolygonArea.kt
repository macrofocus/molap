/*
 * The polygon areas of GeographicLib-Java 2.1 (net.sf.geographiclib.PolygonArea and Accumulator), ported to common
 * Kotlin by Macrofocus GmbH (2026). Left out: the edges given by azimuth and distance (AddEdge, TestEdge) and the test
 * points (TestPoint).
 *
 * Copyright (c) Charles Karney (2013-2022) <charles@karney.com> and licensed under the MIT/X11 License. For more
 * information, see https://geographiclib.sourceforge.io/
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
 * documentation files (the "Software"), to deal in the Software without restriction, including without limitation the
 * rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to
 * permit persons to whom the Software is furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all copies or substantial portions of the
 * Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE
 * WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
 * COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR
 * OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package org.molap.geometry

/**
 * A sum of doubles kept with twice their precision (106 bits, about 32 decimal digits), as s + t: GeographicLib's
 * `Accumulator`, after J. R. Shewchuk, Adaptive Precision Floating-Point Arithmetic and Fast Robust Geometric
 * Predicates, Discrete & Computational Geometry 18(3) 305–363 (1997).
 */
internal class Accumulator(y: Double = 0.0) {
    private var s = y
    private var t = 0.0
    private val p = GeoPair()

    /** A copy of [a]. */
    constructor(a: Accumulator) : this(a.s) {
        t = a.t
    }

    fun set(y: Double) {
        s = y
        t = 0.0
    }

    /** The sum. */
    fun sum(): Double = s

    /** The sum plus [y], the accumulator unchanged. */
    fun sum(y: Double): Double {
        addInternal(p, s, t, y)
        return p.first
    }

    fun add(y: Double) {
        addInternal(p, s, t, y)
        s = p.first
        t = p.second
    }

    fun negate() {
        s = -s
        t = -t
    }

    /** The sum reduced to [−y, y]. */
    fun remainder(y: Double) {
        s = GeoMath.remainder(s, y)
        add(0.0) // renormalized
    }

    private companion object {
        /** [s, t] + y into [p]. */
        fun addInternal(p: GeoPair, s0: Double, t0: Double, y0: Double) {
            // Shewchuk's solution: the exact sum as [s, t, u], accumulated from the least significant end
            var s = s0
            var t = t0
            var y = y0
            GeoMath.sum(p, y, t)
            y = p.first
            val u = p.second
            GeoMath.sum(p, y, s)
            s = p.first
            t = p.second
            // s, t decreasing and non-adjacent: the sum is exactly s + t + u, s, t and u non-adjacent and decreasing
            // (but for zeros). Ideally s = round(s+t+u) and u = round(s+t+u - s); what follows does it approximately
            // (and keeps the order), off by 1 ulp of the less significant word per addition and 1 ulp in the sum
            // reported, as GeographicLib explains: not worth the expense of an exact normalization.
            if (s == 0.0) {
                s = u // then t == 0 too: the result is u
            } else {
                t += u // otherwise u added to t
            }
            p.first = s
            p.second = t
        }
    }
}

/** The result of [PolygonArea.compute]: the [count] of vertices, the [perimeter] (meters) and the [area] (m²). */
internal class PolygonResult(val count: Int, val perimeter: Double, val area: Double)

/**
 * The area and perimeter of a geodesic polygon, its vertices added one at a time (GeographicLib's `PolygonArea`, after
 * section 6 of C. F. F. Karney, Algorithms for geodesics, J. Geodesy 87, 43–55, 2013), or, if [polyline], the length of
 * a line (no closing edge, no area). Self-intersecting polygons are allowed, their areas accumulated algebraically
 * (the two loops of a figure 8 partly cancel). The area and the perimeter are accumulated with twice the precision of
 * doubles, against the loss of accuracy of polygons of many sides. Not thread-safe: one per thread.
 */
internal class PolygonArea(geodesic: Geodesic, private val polyline: Boolean) {
    /** The area of the whole ellipsoid. */
    private val area0 = geodesic.ellipsoidArea
    private val inverse = GeodesicInverse(geodesic)
    private val p = GeoPair()
    private var count = 0
    private var crossings = 0
    private val areasum = Accumulator(0.0)
    private val perimetersum = Accumulator(0.0)
    private var lat0 = Double.NaN
    private var lon0 = Double.NaN
    private var lat1 = Double.NaN
    private var lon1 = Double.NaN

    /** Starts a new polygon (or line). */
    fun clear() {
        count = 0
        crossings = 0
        perimetersum.set(0.0)
        if (!polyline) areasum.set(0.0)
        lat0 = Double.NaN
        lon0 = Double.NaN
        lat1 = Double.NaN
        lon1 = Double.NaN
    }

    /** Adds the vertex ([lat], [lon]), in degrees, [lat] in [−90°, 90°]. */
    fun addPoint(lat: Double, lon: Double) {
        if (count == 0) {
            lat0 = lat
            lat1 = lat
            lon0 = lon
            lon1 = lon
        } else {
            inverse.solve(lat1, lon1, lat, lon, area = !polyline)
            perimetersum.add(inverse.s12)
            if (!polyline) {
                areasum.add(inverse.areaS12)
                crossings += transit(lon1, lon)
            }
            lat1 = lat
            lon1 = lon
        }
        ++count
    }

    /**
     * The perimeter (the length of a line) and the area so far (NaN for a line); counter-clockwise positive, unless
     * [reverse]. With [sign], a polygon traversed the "wrong" way has a negative area, in (−A/2, A/2] (A the area of
     * the ellipsoid), rather than that of the rest of the ellipsoid, in [0, A). Vertices can be added afterwards.
     */
    fun compute(reverse: Boolean = false, sign: Boolean = true): PolygonResult {
        if (count < 2) return PolygonResult(count, 0.0, if (polyline) Double.NaN else 0.0)
        if (polyline) return PolygonResult(count, perimetersum.sum(), Double.NaN)

        inverse.solve(lat1, lon1, lat0, lon0, area = true)
        val tempsum = Accumulator(areasum)
        tempsum.add(inverse.areaS12)
        return PolygonResult(
            count, perimetersum.sum(inverse.s12),
            areaReduce(tempsum, area0, crossings + transit(lon1, lon0), reverse, sign),
        )
    }

    /** 1 or −1 if the edge from [lon1] to [lon2] crosses the prime meridian eastwards or westwards, 0 otherwise. */
    private fun transit(lon1: Double, lon2: Double): Int {
        // lon12 as the inverse problem computes it
        GeoMath.angDiff(p, lon1, lon2)
        val lon12 = p.first
        val l1 = GeoMath.angNormalize(lon1)
        val l2 = GeoMath.angNormalize(lon2)
        return if (lon12 > 0 && ((l1 < 0 && l2 >= 0) || (l1 > 0 && l2 == 0.0))) 1
        else if (lon12 < 0 && l1 >= 0 && l2 < 0) -1 else 0
    }

    private companion object {
        /** The accumulated [area] reduced to its range (GeographicLib's `AreaReduceA`). */
        fun areaReduce(area: Accumulator, area0: Double, crossings: Int, reverse: Boolean, sign: Boolean): Double {
            area.remainder(area0)
            if ((crossings and 1) != 0) area.add((if (area.sum() < 0) 1 else -1) * area0 / 2)
            // the area is clockwise: counter-clockwise unless reverse
            if (!reverse) area.negate()
            // in (-area0/2, area0/2] if sign, in [0, area0) otherwise
            if (sign) {
                if (area.sum() > area0 / 2) area.add(-area0)
                else if (area.sum() <= -area0 / 2) area.add(+area0)
            } else {
                if (area.sum() >= area0) area.add(-area0)
                else if (area.sum() < 0) area.add(+area0)
            }
            return 0 + area.sum()
        }
    }
}
