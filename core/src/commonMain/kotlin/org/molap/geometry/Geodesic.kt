/*
 * The inverse geodesic problem of GeographicLib-Java 2.1 (net.sf.geographiclib.Geodesic and GeoMath), ported to common
 * Kotlin by Macrofocus GmbH (2026): the distance, the arc length, the azimuths and the area term of the geodesic between
 * two points of an ellipsoid of revolution, with the series of order 6 (GEOGRAPHICLIB_GEODESIC_ORDER). Left out: the
 * direct problem, geodesic lines, the reduced length and the geodesic scales as results.
 *
 * Copyright (c) Charles Karney (2009-2022) <charles@karney.com> and licensed under the MIT/X11 License. For more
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

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln1p
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.withSign

/** Two doubles, how the functions of [GeoMath] return two values (GeographicLib's `Pair`). */
internal class GeoPair(var first: Double = 0.0, var second: Double = 0.0)

/**
 * GeographicLib's `GeoMath`: the functions of angles in degrees that keep their exact properties (sin 30° = 1/2,
 * longitudes reduced exactly), the error-free sum. Written to give the same doubles on every platform as on the JVM:
 * the remainders exact (Kotlin's `%` is C's `fmod` everywhere; [remainder] is Java's `Math.IEEEremainder`), the
 * conversions between degrees and radians by Java's factors, the rounding of [sincosd] that of Java's `Math.round`.
 */
internal object GeoMath {
    /** The binary digits of the fraction of a double. */
    const val DIGITS = 53

    /** Java's `Math.toRadians` and `Math.toDegrees` multiply by these (0.017453292519943295 and 57.29577951308232). */
    private const val RADIANS_PER_DEGREE = PI / 180
    private const val DEGREES_PER_RADIAN = 180 / PI

    fun toRadians(x: Double): Double = x * RADIANS_PER_DEGREE

    fun toDegrees(x: Double): Double = x * DEGREES_PER_RADIAN

    fun sq(x: Double): Double = x * x

    /** atanh(x) by ln1p, odd. */
    fun atanh(x: Double): Double {
        var y = abs(x)
        y = ln1p(2 * y / (1 - y)) / 2
        return if (x > 0) y else if (x < 0) -y else x
    }

    /** ([sinx], [cosx]) scaled so that their squares add up to 1. */
    fun norm(p: GeoPair, sinx: Double, cosx: Double) {
        val r = hypot(sinx, cosx)
        p.first = sinx / r
        p.second = cosx / r
    }

    /** The error-free sum: s = round(u + v), t = u + v − s (Knuth, TAOCP, Vol 2, 4.2.2, Theorem B). */
    fun sum(p: GeoPair, u: Double, v: Double) {
        val s = u + v
        var up = s - v
        var vpp = s - up
        up -= u
        vpp -= v
        val t = if (s != 0.0) 0.0 - (up + vpp) else s
        p.first = s
        p.second = t
    }

    /** Σ p[s + i] x^(n − i) for i in 0..n, by Horner's method; 0 if n < 0, p[s] if n = 0. */
    fun polyval(n: Int, p: DoubleArray, s: Int, x: Double): Double {
        var order = n
        var i = s
        var y = if (order < 0) 0.0 else p[i++]
        while (--order >= 0) y = y * x + p[i++]
        return y
    }

    /** x coarsened near zero (the smallest gap 1/2^57, 0.7 pm on the Earth for degrees), so that tiny angles are 0. */
    fun angRound(x: Double): Double {
        val z = 1 / 16.0
        var y = abs(x)
        // z - (z - y) is not y: kept as written
        y = if (y < z) z - (z - y) else y
        return y.withSign(x)
    }

    /** The angle [x] (degrees) reduced to [−180°, 180°], 180 keeping the sign of [x]. */
    fun angNormalize(x: Double): Double {
        val y = remainder(x, 360.0)
        return if (abs(y) == 180.0) 180.0.withSign(x) else y
    }

    /** [x] if it is a latitude (in [−90°, 90°]), NaN otherwise. */
    fun latFix(x: Double): Double = if (abs(x) > 90) Double.NaN else x

    /**
     * y − x reduced exactly to [−180°, 180°], as the rounded difference (first) and its error (second); at ±0° and
     * ±180°, the sign of the difference is that of y − x.
     */
    fun angDiff(p: GeoPair, x: Double, y: Double) {
        sum(p, remainder(-x, 360.0), remainder(y, 360.0))
        sum(p, remainder(p.first, 360.0), p.second)
        if (p.first == 0.0 || abs(p.first) == 180.0) {
            // if the error is 0, the sign of y - x; otherwise (d = ±180) the difference and its error of opposite signs
            p.first = p.first.withSign(if (p.second == 0.0) y - x else -p.second)
        }
    }

    /** The sine and cosine of [x] degrees, exact at the multiples of 30° and 45° (sin 9° = cos 81° = −sin 123456789°). */
    fun sincosd(p: GeoPair, x: Double) {
        // reduced exactly to [-45, 45] before the conversion to radians
        var d = x % 360.0
        val q = javaRound(d / 90)
        d -= 90 * q
        val r = toRadians(d)
        sinCosOfReduced(p, x, d, r, q)
    }

    /** [sincosd] of [x] + [t], [t] a small correction of [x] (in [−180°, 180°]). */
    fun sincosde(p: GeoPair, x: Double, t: Double) {
        var d = x % 360.0
        val q = javaRound(d / 90)
        d -= 90 * q
        val r = toRadians(angRound(d + t))
        sinCosOfReduced(p, x, d, r, q)
    }

    private fun sinCosOfReduced(p: GeoPair, x: Double, d: Double, r: Double, q: Int) {
        var s = sin(r)
        var c = cos(r)
        if (abs(d) == 45.0) {
            c = sqrt(0.5)
            s = c.withSign(r)
        } else if (abs(d) == 30.0) {
            c = sqrt(0.75)
            s = 0.5.withSign(r)
        }
        var sinx: Double
        val cosx: Double
        when (q and 3) {
            0 -> { sinx = s; cosx = c }
            1 -> { sinx = c; cosx = -s }
            2 -> { sinx = -s; cosx = -c }
            else -> { sinx = -c; cosx = s }
        }
        if (sinx == 0.0) sinx = sinx.withSign(x)
        p.first = sinx
        p.second = 0.0 + cosx
    }

    /** Java's `(int) Math.round(x)`: the nearest integer, ties upwards; 0 for NaN. */
    private fun javaRound(x: Double): Int {
        val f = floor(x)
        return (if (x - f >= 0.5) f + 1 else f).toInt()
    }

    /** atan2(y, x) in degrees, in [−180°, 180°], computed in [−45°, 45°] then moved to its quadrant. */
    fun atan2d(y: Double, x: Double): Double {
        var yy = y
        var xx = x
        var q = 0
        if (abs(yy) > abs(xx)) {
            val t = xx
            xx = yy
            yy = t
            q = 2
        }
        if (xx < 0) {
            xx = -xx
            ++q
        }
        // here xx >= 0 and xx >= abs(yy), so the angle is in [-pi/4, pi/4]
        var ang = toDegrees(atan2(yy, xx))
        when (q) {
            1 -> ang = 180.0.withSign(yy) - ang
            2 -> ang = 90 - ang
            3 -> ang = -90 + ang
        }
        return ang
    }

    /**
     * IEEE 754's remainder, as Java's `Math.IEEEremainder` and C's `remainder`: x − n y, n the integer nearest to x / y
     * (the even one of two), exact, its sign that of x when it is 0. From `fmod` (exact), then into [−|y|/2, |y|/2].
     */
    fun remainder(x: Double, y: Double): Double {
        val m = abs(y)
        var r = x % m
        val twice = 2 * abs(r)
        // past the half, or on it with an odd quotient (|x fmod 2m| = (quotient mod 2) m + |r|)
        if (twice > m || (twice == m && abs(x % (2 * m)) >= m)) r -= m.withSign(r)
        return r
    }
}

/**
 * The geodesics of the ellipsoid of equatorial radius [a] (meters) and flattening [f] (0 for a sphere, negative for a
 * prolate ellipsoid): GeographicLib's `Geodesic` (C. F. F. Karney, Algorithms for geodesics, J. Geodesy 87, 43–55, 2013),
 * its constants and the coefficients of its series. Immutable, shared by threads; each solves its problems with its own
 * [GeodesicInverse].
 */
internal class Geodesic(val a: Double, val f: Double) {
    val f1: Double = 1 - f
    val e2: Double = f * (2 - f)
    /** e² / (1 − e²) */
    val ep2: Double = e2 / GeoMath.sq(f1)
    val n: Double = f / (2 - f)
    val b: Double = a * f1
    /** The square of the authalic radius. */
    val c2: Double = (GeoMath.sq(a) + GeoMath.sq(b) *
        (if (e2 == 0.0) 1.0 else (if (e2 > 0) GeoMath.atanh(sqrt(e2)) else atan(sqrt(-e2))) / sqrt(abs(e2)))) / 2
    /**
     * The arc length below which a line is "really short": the relative error of the auxiliary sphere's solution,
     * with dnm at (bet1 + bet2) / 2, is sig12² |f| min(1, 1 − f/2) / 2; this makes it ε, with a safety factor of 0.1.
     */
    val etol2: Double = 0.1 * TOL2 / sqrt(maxOf(0.001, abs(f)) * minOf(1.0, 1 - f / 2) / 2)

    private val A3x = DoubleArray(N_A3X)
    private val C3x = DoubleArray(N_C3X)
    private val C4x = DoubleArray(N_C4X)

    init {
        require(a.isFinite() && a > 0) { "The equatorial radius is not positive: $a" }
        require(b.isFinite() && b > 0) { "The polar semi-axis is not positive: $b (flattening $f)" }
        a3coeff()
        c3coeff()
        c4coeff()
    }

    /** The area of the whole ellipsoid, in square meters. */
    val ellipsoidArea: Double get() = 4 * PI * c2

    /** A3, the mean of d/dσ I3. */
    fun a3f(eps: Double): Double = GeoMath.polyval(N_A3 - 1, A3x, 0, eps)

    /** The coefficients C3[1] to C3[5] of the Fourier series of B3, into [c]. */
    fun c3f(eps: Double, c: DoubleArray) {
        var mult = 1.0
        var o = 0
        for (l in 1 until N_C3) { // l is the index of C3[l]
            val m = N_C3 - l - 1 // the order of the polynomial in eps
            mult *= eps
            c[l] = mult * GeoMath.polyval(m, C3x, o, eps)
            o += m + 1
        }
    }

    /** The coefficients C4[0] to C4[5] of the Fourier series of the area, into [c]. */
    fun c4f(eps: Double, c: DoubleArray) {
        var mult = 1.0
        var o = 0
        for (l in 0 until N_C4) { // l is the index of C4[l]
            val m = N_C4 - l - 1 // the order of the polynomial in eps
            c[l] = mult * GeoMath.polyval(m, C4x, o, eps)
            o += m + 1
            mult *= eps
        }
    }

    private fun a3coeff() {
        val coeff = doubleArrayOf(
            // A3, coeff of eps^5, polynomial in n of order 0
            -3.0, 128.0,
            // A3, coeff of eps^4, polynomial in n of order 1
            -2.0, -3.0, 64.0,
            // A3, coeff of eps^3, polynomial in n of order 2
            -1.0, -3.0, -1.0, 16.0,
            // A3, coeff of eps^2, polynomial in n of order 2
            3.0, -1.0, -2.0, 8.0,
            // A3, coeff of eps^1, polynomial in n of order 1
            1.0, -1.0, 2.0,
            // A3, coeff of eps^0, polynomial in n of order 0
            1.0, 1.0,
        )
        var o = 0
        var k = 0
        for (j in N_A3 - 1 downTo 0) { // coeff of eps^j
            val m = minOf(N_A3 - j - 1, j) // order of polynomial in n
            A3x[k++] = GeoMath.polyval(m, coeff, o, n) / coeff[o + m + 1]
            o += m + 2
        }
    }

    private fun c3coeff() {
        val coeff = doubleArrayOf(
            // C3[1], coeff of eps^5, polynomial in n of order 0
            3.0, 128.0,
            // C3[1], coeff of eps^4, polynomial in n of order 1
            2.0, 5.0, 128.0,
            // C3[1], coeff of eps^3, polynomial in n of order 2
            -1.0, 3.0, 3.0, 64.0,
            // C3[1], coeff of eps^2, polynomial in n of order 2
            -1.0, 0.0, 1.0, 8.0,
            // C3[1], coeff of eps^1, polynomial in n of order 1
            -1.0, 1.0, 4.0,
            // C3[2], coeff of eps^5, polynomial in n of order 0
            5.0, 256.0,
            // C3[2], coeff of eps^4, polynomial in n of order 1
            1.0, 3.0, 128.0,
            // C3[2], coeff of eps^3, polynomial in n of order 2
            -3.0, -2.0, 3.0, 64.0,
            // C3[2], coeff of eps^2, polynomial in n of order 2
            1.0, -3.0, 2.0, 32.0,
            // C3[3], coeff of eps^5, polynomial in n of order 0
            7.0, 512.0,
            // C3[3], coeff of eps^4, polynomial in n of order 1
            -10.0, 9.0, 384.0,
            // C3[3], coeff of eps^3, polynomial in n of order 2
            5.0, -9.0, 5.0, 192.0,
            // C3[4], coeff of eps^5, polynomial in n of order 0
            7.0, 512.0,
            // C3[4], coeff of eps^4, polynomial in n of order 1
            -14.0, 7.0, 512.0,
            // C3[5], coeff of eps^5, polynomial in n of order 0
            21.0, 2560.0,
        )
        var o = 0
        var k = 0
        for (l in 1 until N_C3) { // l is index of C3[l]
            for (j in N_C3 - 1 downTo l) { // coeff of eps^j
                val m = minOf(N_C3 - j - 1, j) // order of polynomial in n
                C3x[k++] = GeoMath.polyval(m, coeff, o, n) / coeff[o + m + 1]
                o += m + 2
            }
        }
    }

    private fun c4coeff() {
        val coeff = doubleArrayOf(
            // C4[0], coeff of eps^5, polynomial in n of order 0
            97.0, 15015.0,
            // C4[0], coeff of eps^4, polynomial in n of order 1
            1088.0, 156.0, 45045.0,
            // C4[0], coeff of eps^3, polynomial in n of order 2
            -224.0, -4784.0, 1573.0, 45045.0,
            // C4[0], coeff of eps^2, polynomial in n of order 3
            -10656.0, 14144.0, -4576.0, -858.0, 45045.0,
            // C4[0], coeff of eps^1, polynomial in n of order 4
            64.0, 624.0, -4576.0, 6864.0, -3003.0, 15015.0,
            // C4[0], coeff of eps^0, polynomial in n of order 5
            100.0, 208.0, 572.0, 3432.0, -12012.0, 30030.0, 45045.0,
            // C4[1], coeff of eps^5, polynomial in n of order 0
            1.0, 9009.0,
            // C4[1], coeff of eps^4, polynomial in n of order 1
            -2944.0, 468.0, 135135.0,
            // C4[1], coeff of eps^3, polynomial in n of order 2
            5792.0, 1040.0, -1287.0, 135135.0,
            // C4[1], coeff of eps^2, polynomial in n of order 3
            5952.0, -11648.0, 9152.0, -2574.0, 135135.0,
            // C4[1], coeff of eps^1, polynomial in n of order 4
            -64.0, -624.0, 4576.0, -6864.0, 3003.0, 135135.0,
            // C4[2], coeff of eps^5, polynomial in n of order 0
            8.0, 10725.0,
            // C4[2], coeff of eps^4, polynomial in n of order 1
            1856.0, -936.0, 225225.0,
            // C4[2], coeff of eps^3, polynomial in n of order 2
            -8448.0, 4992.0, -1144.0, 225225.0,
            // C4[2], coeff of eps^2, polynomial in n of order 3
            -1440.0, 4160.0, -4576.0, 1716.0, 225225.0,
            // C4[3], coeff of eps^5, polynomial in n of order 0
            -136.0, 63063.0,
            // C4[3], coeff of eps^4, polynomial in n of order 1
            1024.0, -208.0, 105105.0,
            // C4[3], coeff of eps^3, polynomial in n of order 2
            3584.0, -3328.0, 1144.0, 315315.0,
            // C4[4], coeff of eps^5, polynomial in n of order 0
            -128.0, 135135.0,
            // C4[4], coeff of eps^4, polynomial in n of order 1
            -2560.0, 832.0, 405405.0,
            // C4[5], coeff of eps^5, polynomial in n of order 0
            128.0, 99099.0,
        )
        var o = 0
        var k = 0
        for (l in 0 until N_C4) { // l is index of C4[l]
            for (j in N_C4 - 1 downTo l) { // coeff of eps^j
                val m = N_C4 - j - 1 // order of polynomial in n
                C4x[k++] = GeoMath.polyval(m, coeff, o, n) / coeff[o + m + 1]
                o += m + 2
            }
        }
    }

    internal companion object {
        /** The order of the expansions (GEOGRAPHICLIB_GEODESIC_ORDER). */
        const val ORDER = 6
        const val N_A1 = ORDER
        const val N_C1 = ORDER
        const val N_A2 = ORDER
        const val N_C2 = ORDER
        const val N_A3 = ORDER
        const val N_A3X = N_A3
        const val N_C3 = ORDER
        const val N_C3X = (N_C3 * (N_C3 - 1)) / 2
        const val N_C4 = ORDER
        const val N_C4X = (N_C4 * (N_C4 + 1)) / 2
        const val MAXIT1 = 20
        const val MAXIT2 = MAXIT1 + GeoMath.DIGITS + 10

        /** The guard against underflow, √(the smallest normal double): TINY ε > 0 and TINY + ε == ε. */
        val TINY: Double = sqrt(2.2250738585072014E-308)
        /** The ulp of 1. */
        const val TOL0: Double = 2.220446049250313E-16
        /** 200 (not 100) TOL0: the inverse case 52.784459512564 0 -52.784459512563990912 179.634407464943777557. */
        const val TOL1: Double = 200 * TOL0
        val TOL2: Double = sqrt(TOL0)
        /** The check on the bisection interval. */
        const val TOLB: Double = TOL0
        val XTHRESH: Double = 1000 * TOL2

        /**
         * Σ c[i] sin(2 i x) for i in 1..n if [sinp], Σ c[i] cos((2 i + 1) x) for i in 0..n−1 otherwise (c[0] unused
         * for the sines), n from the size of [c], by Clenshaw's summation.
         */
        fun sinCosSeries(sinp: Boolean, sinx: Double, cosx: Double, c: DoubleArray): Double {
            var k = c.size // one beyond the last element
            var n = k - (if (sinp) 1 else 0)
            val ar = 2 * (cosx - sinx) * (cosx + sinx) // 2 cos(2 x)
            var y0 = if ((n and 1) != 0) c[--k] else 0.0
            var y1 = 0.0 // the accumulators of the sum
            // now n is even
            n /= 2
            while (n-- != 0) {
                // unrolled twice, so that the accumulators return to their roles
                y1 = ar * y0 - y1 + c[--k]
                y0 = ar * y1 - y0 + c[--k]
            }
            return if (sinp) 2 * sinx * cosx * y0 // sin(2 x) y0
            else cosx * (y0 - y1) // cos(x) (y0 - y1)
        }

        /** A1 − 1, the mean of d/dσ I1, minus 1. */
        fun a1m1f(eps: Double): Double {
            // (1-eps)*A1-1, polynomial in eps2 of order 3
            val coeff = A1M1_COEFF
            val m = N_A1 / 2
            val t = GeoMath.polyval(m, coeff, 0, GeoMath.sq(eps)) / coeff[m + 1]
            return (t + eps) / (1 - eps)
        }

        /** The coefficients C1[1] to C1[6] of the Fourier series of B1, into [c]. */
        fun c1f(eps: Double, c: DoubleArray) {
            val coeff = C1_COEFF
            val eps2 = GeoMath.sq(eps)
            var d = eps
            var o = 0
            for (l in 1..N_C1) { // l is index of C1p[l]
                val m = (N_C1 - l) / 2 // order of polynomial in eps^2
                c[l] = d * GeoMath.polyval(m, coeff, o, eps2) / coeff[o + m + 1]
                o += m + 2
                d *= eps
            }
        }

        /** A2 − 1, the mean of d/dσ I2, minus 1. */
        fun a2m1f(eps: Double): Double {
            // (eps+1)*A2-1, polynomial in eps2 of order 3
            val coeff = A2M1_COEFF
            val m = N_A2 / 2
            val t = GeoMath.polyval(m, coeff, 0, GeoMath.sq(eps)) / coeff[m + 1]
            return (t - eps) / (1 + eps)
        }

        /** The coefficients C2[1] to C2[6] of the Fourier series of B2, into [c]. */
        fun c2f(eps: Double, c: DoubleArray) {
            val coeff = C2_COEFF
            val eps2 = GeoMath.sq(eps)
            var d = eps
            var o = 0
            for (l in 1..N_C2) { // l is index of C2[l]
                val m = (N_C2 - l) / 2 // order of polynomial in eps^2
                c[l] = d * GeoMath.polyval(m, coeff, o, eps2) / coeff[o + m + 1]
                o += m + 2
                d *= eps
            }
        }

        private val A1M1_COEFF = doubleArrayOf(1.0, 4.0, 64.0, 0.0, 256.0)

        private val C1_COEFF = doubleArrayOf(
            // C1[1]/eps^1, polynomial in eps2 of order 2
            -1.0, 6.0, -16.0, 32.0,
            // C1[2]/eps^2, polynomial in eps2 of order 2
            -9.0, 64.0, -128.0, 2048.0,
            // C1[3]/eps^3, polynomial in eps2 of order 1
            9.0, -16.0, 768.0,
            // C1[4]/eps^4, polynomial in eps2 of order 1
            3.0, -5.0, 512.0,
            // C1[5]/eps^5, polynomial in eps2 of order 0
            -7.0, 1280.0,
            // C1[6]/eps^6, polynomial in eps2 of order 0
            -7.0, 2048.0,
        )

        private val A2M1_COEFF = doubleArrayOf(-11.0, -28.0, -192.0, 0.0, 256.0)

        private val C2_COEFF = doubleArrayOf(
            // C2[1]/eps^1, polynomial in eps2 of order 2
            1.0, 2.0, 16.0, 32.0,
            // C2[2]/eps^2, polynomial in eps2 of order 2
            35.0, 64.0, 384.0, 2048.0,
            // C2[3]/eps^3, polynomial in eps2 of order 1
            15.0, 80.0, 768.0,
            // C2[4]/eps^4, polynomial in eps2 of order 1
            7.0, 35.0, 512.0,
            // C2[5]/eps^5, polynomial in eps2 of order 0
            63.0, 1280.0,
            // C2[6]/eps^6, polynomial in eps2 of order 0
            77.0, 2048.0,
        )
    }
}

/**
 * GeographicLib's `Geodesic.Inverse` (its `InverseInt`, `Lengths`, `Astroid`, `InverseStart` and `Lambda12`) on the
 * ellipsoid of [geodesic]: the shortest geodesic between two points. Holds the scratch space of one thread and the
 * results of the last [solve]: [s12], [areaS12], [a12], [azi1], [azi2].
 *
 * The notation (Karney 2013): φ the latitude, β the latitude on the auxiliary sphere, ω the longitude on it, λ the
 * longitude, α the azimuth of the great circle, σ the arc length along it, s the distance; at the equator crossing
 * northwards β = φ = 0, ω = λ = 0, α = α0, σ = s = 0. A suffix 12 is a difference (s12 = s2 − s1); a prefix s or c is a
 * sine or a cosine.
 */
internal class GeodesicInverse(private val geodesic: Geodesic) {
    /** The distance between the points, in meters. */
    var s12: Double = Double.NaN
        private set

    /**
     * GeographicLib's S12: the area between the geodesic and the equator, in square meters (counter-clockwise
     * positive). Not named S12, whose getter would clash with that of [s12] on the JVM.
     */
    var areaS12: Double = Double.NaN
        private set

    /** The arc length on the auxiliary sphere, in degrees. */
    var a12: Double = Double.NaN
        private set

    private var salp1 = Double.NaN
    private var calp1 = Double.NaN
    private var salp2 = Double.NaN
    private var calp2 = Double.NaN

    /** The azimuth at the first point, in degrees. */
    val azi1: Double get() = GeoMath.atan2d(salp1, calp1)

    /** The azimuth at the second point, in degrees. */
    val azi2: Double get() = GeoMath.atan2d(salp2, calp2)

    private val p = GeoPair()
    // the coefficients of the series (index zero unused in C1a and C2a)
    private val c1a = DoubleArray(Geodesic.N_C1 + 1)
    private val c2a = DoubleArray(Geodesic.N_C2 + 1)
    private val c3a = DoubleArray(Geodesic.N_C3)
    private val c4a = DoubleArray(Geodesic.N_C4)

    // the results of lengths (GeographicLib's LengthsV)
    private var s12b = Double.NaN
    private var m12b = Double.NaN
    private var m0 = Double.NaN

    // the results of inverseStart (InverseStartV)
    private var startSig12 = Double.NaN
    private var startSalp1 = Double.NaN
    private var startCalp1 = Double.NaN
    private var startSalp2 = Double.NaN
    private var startCalp2 = Double.NaN
    private var startDnm = Double.NaN

    // the results of lambda12 (Lambda12V)
    private var wLam12 = Double.NaN
    private var wSalp2 = Double.NaN
    private var wCalp2 = Double.NaN
    private var wSig12 = Double.NaN
    private var wSsig1 = Double.NaN
    private var wCsig1 = Double.NaN
    private var wSsig2 = Double.NaN
    private var wCsig2 = Double.NaN
    private var wEps = Double.NaN
    private var wDomg12 = Double.NaN
    private var wDlam12 = Double.NaN

    /**
     * Solves the inverse problem between ([lat1], [lon1]) and ([lat2], [lon2]), in degrees (latitudes in [−90°, 90°]):
     * [s12], [a12], the azimuths, and [areaS12] if [area] (NaN otherwise). If a point is at a pole, its azimuth is that of
     * the limit along its meridian.
     */
    fun solve(lat1: Double, lon1: Double, lat2: Double, lon2: Double, area: Boolean) {
        val g = geodesic
        val p = p
        s12b = Double.NaN
        m12b = Double.NaN
        m0 = Double.NaN
        areaS12 = Double.NaN
        // The difference of longitudes (AngDiff does this carefully), in [-180, 180], -180 only for the west-going
        // geodesics, 180 for the east-going and meridional ones
        var phi1 = GeoMath.latFix(lat1)
        var phi2 = GeoMath.latFix(lat2)
        // really close to the equator: on it
        phi1 = GeoMath.angRound(phi1)
        phi2 = GeoMath.angRound(phi2)
        GeoMath.angDiff(p, lon1, lon2)
        var lon12 = p.first
        var lon12s = p.second
        // the difference of longitudes made positive
        var lonsign = 1.0.withSign(lon12).toInt()
        lon12 *= lonsign
        lon12s *= lonsign
        val lam12 = GeoMath.toRadians(lon12)
        // the sine and cosine of lon12 + its error (with AngRound)
        GeoMath.sincosde(p, lon12, lon12s)
        val slam12 = p.first
        val clam12 = p.second
        lon12s = (180 - lon12) - lon12s // the supplementary difference of longitudes

        // the point of the higher (absolute) latitude first; a NaN latitude becomes lat1
        val swapp = if (abs(phi1) < abs(phi2) || phi2.isNaN()) -1 else 1
        if (swapp < 0) {
            lonsign *= -1
            val t = phi1
            phi1 = phi2
            phi2 = t
        }
        // lat1 <= 0
        val latsign = 1.0.withSign(-phi1).toInt()
        phi1 *= latsign
        phi2 *= latsign
        // Now 0 <= lon12 <= 180, -90 <= lat1 <= 0, lat1 <= lat2 <= -lat1; lonsign, swapp and latsign record the
        // transformations to this canonical form (1: unchanged), which leaves few cases to check and enforces some
        // symmetries in the results

        GeoMath.sincosd(p, phi1)
        var sbet1 = g.f1 * p.first
        var cbet1 = p.second
        // cbet1 = +epsilon at the poles; on beta, so that sig12 <= 2 tiny for two points at the same pole
        GeoMath.norm(p, sbet1, cbet1)
        sbet1 = p.first
        cbet1 = p.second
        cbet1 = maxOf(Geodesic.TINY, cbet1)

        GeoMath.sincosd(p, phi2)
        var sbet2 = g.f1 * p.first
        var cbet2 = p.second
        // cbet2 = +epsilon at the poles
        GeoMath.norm(p, sbet2, cbet2)
        sbet2 = p.first
        cbet2 = p.second
        cbet2 = maxOf(Geodesic.TINY, cbet2)

        // If cbet1 < -sbet1, cbet2 - cbet1 is a sensitive measure of |bet1| - |bet2|; otherwise abs(sbet2) + sbet1 is a
        // better one (as Lambda12 assigns calp2). When they vanish, bet2 = +/- bet1 exactly (the inverse problem
        // 48.522876735459 0 -48.52287673545898293 179.599720456223079643 needs it).
        if (cbet1 < -sbet1) {
            if (cbet2 == cbet1) sbet2 = sbet1.withSign(sbet2)
        } else {
            if (abs(sbet2) == -sbet1) cbet2 = cbet1
        }

        val dn1 = sqrt(1 + g.ep2 * GeoMath.sq(sbet1))
        val dn2 = sqrt(1 + g.ep2 * GeoMath.sq(sbet2))

        var a12 = Double.NaN
        var sig12 = Double.NaN
        var calp1 = Double.NaN
        var salp1 = Double.NaN
        var calp2 = Double.NaN
        var salp2 = Double.NaN
        var s12x = Double.NaN

        var meridian = phi1 == -90.0 || slam12 == 0.0

        if (meridian) {
            // The points are on one full meridian, so the geodesic might be along it
            calp1 = clam12
            salp1 = slam12 // towards the longitude of the target
            calp2 = 1.0
            salp2 = 0.0 // northwards at the target
            // tan(bet) = tan(sig) * cos(alp)
            val ssig1 = sbet1
            val csig1 = calp1 * cbet1
            val ssig2 = sbet2
            val csig2 = calp2 * cbet2
            // sig12 = sig2 - sig1 (max(+0.0, -0.0) is +0.0, as Java's)
            sig12 = atan2(maxOf(0.0, csig1 * ssig2 - ssig1 * csig2), csig1 * csig2 + ssig1 * ssig2)
            lengths(g.n, sig12, ssig1, csig1, dn1, ssig2, csig2, dn2, distance = true, reducedLength = true)
            s12x = s12b
            val m12x = m12b // the reduced length / b, not returned
            // sig12 too: lines of zero length may give m12 < 0 (20.001 0 20.001 0); sig12 > pi/2 for a meridional
            // geodesic that is not a shortest path
            if (sig12 < Geodesic.TOL2 || m12x >= 0) {
                // at least 2, for 90 0 90 180; no negative s12 or m12 for short lines
                if (sig12 < 3 * Geodesic.TINY || (sig12 < Geodesic.TOL0 && (s12x < 0 || m12x < 0))) {
                    sig12 = 0.0
                    s12x = 0.0
                }
                s12x *= g.b
                a12 = GeoMath.toDegrees(sig12)
            } else {
                // m12 < 0: prolate and too close to antipodal
                meridian = false
            }
        }

        var omg12 = Double.NaN
        var somg12 = 2.0
        var comg12 = Double.NaN
        if (!meridian && sbet1 == 0.0 && // and sbet2 == 0
            // as Lambda12 does with calp1 = 0
            (g.f <= 0 || lon12s >= g.f * 180)
        ) {
            // The geodesic runs along the equator
            calp1 = 0.0
            calp2 = 0.0
            salp1 = 1.0
            salp2 = 1.0
            s12x = g.a * lam12
            sig12 = lam12 / g.f1
            omg12 = sig12
            a12 = lon12 / g.f1
        } else if (!meridian) {
            // The points are in a hemisphere bounded by a meridian, and the geodesic is neither meridional nor
            // equatorial: a starting point for Newton's method
            inverseStart(sbet1, cbet1, dn1, sbet2, cbet2, dn2, lam12, slam12, clam12)
            sig12 = startSig12
            salp1 = startSalp1
            calp1 = startCalp1
            salp2 = startSalp2
            calp2 = startCalp2
            val dnm = startDnm

            if (sig12 >= 0) {
                // Short lines (inverseStart set salp2, calp2 and dnm)
                s12x = sig12 * g.b * dnm
                a12 = GeoMath.toDegrees(sig12)
                omg12 = lam12 / (g.f1 * dnm)
            } else {
                // Newton's method on f(alp1) = lambda12(alp1) - lam12 = 0, with a wrinkle: f has exactly one root in
                // (0, pi) and its derivative is positive there, so f > 0 above the root and < 0 below. A range
                // (alp1a, alp1b) bracketing the root shrinks with each evaluation where it can; Newton's method restarts
                // from the middle of the range when the derivative is negative (the next value farther from the root)
                // or the next value is outside (0, pi).
                var ssig1 = Double.NaN
                var csig1 = Double.NaN
                var ssig2 = Double.NaN
                var csig2 = Double.NaN
                var eps = Double.NaN
                var domg12 = Double.NaN
                var numit = 0
                // the bracketing range
                var salp1a = Geodesic.TINY
                var calp1a = 1.0
                var salp1b = Geodesic.TINY
                var calp1b = -1.0
                var tripn = false
                var tripb = false
                while (true) {
                    // the WGS84 test set: mean = 1.47, sd = 1.25, max = 16; WGS84 and random input: mean = 2.85, sd = 0.60
                    lambda12(sbet1, cbet1, dn1, sbet2, cbet2, dn2, salp1, calp1, slam12, clam12, numit < Geodesic.MAXIT1)
                    val v = wLam12
                    salp2 = wSalp2
                    calp2 = wCalp2
                    sig12 = wSig12
                    ssig1 = wSsig1
                    csig1 = wCsig1
                    ssig2 = wSsig2
                    csig2 = wCsig2
                    eps = wEps
                    domg12 = wDomg12
                    val dv = wDlam12
                    // the test reversed to let NaNs escape; enough bisections for an accurate result
                    if (tripb || !(abs(v) >= (if (tripn) 8 else 1) * Geodesic.TOL0) || numit == Geodesic.MAXIT2) break
                    // the bracketing values updated
                    if (v > 0 && (numit > Geodesic.MAXIT1 || calp1 / salp1 > calp1b / salp1b)) {
                        salp1b = salp1
                        calp1b = calp1
                    } else if (v < 0 && (numit > Geodesic.MAXIT1 || calp1 / salp1 < calp1a / salp1a)) {
                        salp1a = salp1
                        calp1a = calp1
                    }
                    var newton = false
                    if (numit < Geodesic.MAXIT1 && dv > 0) {
                        val dalp1 = -v / dv
                        if (abs(dalp1) < PI) {
                            val sdalp1 = sin(dalp1)
                            val cdalp1 = cos(dalp1)
                            val nsalp1 = salp1 * cdalp1 + calp1 * sdalp1
                            if (nsalp1 > 0) {
                                calp1 = calp1 * cdalp1 - salp1 * sdalp1
                                salp1 = nsalp1
                                GeoMath.norm(p, salp1, calp1)
                                salp1 = p.first
                                calp1 = p.second
                                // the convergence is not quadratic in some regimes (the slope -> 0): conditions on
                                // epsilon rather than its square root
                                tripn = abs(v) <= 16 * Geodesic.TOL0
                                newton = true
                            }
                        }
                    }
                    if (!newton) {
                        // dv was not positive, or the new value outside the legal range: the middle of the bracket
                        // (not needed for WGS84, but for more eccentric ellipsoids; with the starting guess alp1 = 90°:
                        // the WGS84 test set: mean = 5.21, sd = 3.93, max = 24; random input: mean = 4.74, sd = 0.99)
                        salp1 = (salp1a + salp1b) / 2
                        calp1 = (calp1a + calp1b) / 2
                        GeoMath.norm(p, salp1, calp1)
                        salp1 = p.first
                        calp1 = p.second
                        tripn = false
                        tripb = (abs(salp1a - salp1) + (calp1a - calp1) < Geodesic.TOLB ||
                            abs(salp1 - salp1b) + (calp1 - calp1b) < Geodesic.TOLB)
                    }
                    ++numit
                }
                // the distance (the reduced length and the geodesic scales are not asked for)
                lengths(eps, sig12, ssig1, csig1, dn1, ssig2, csig2, dn2, distance = true, reducedLength = false)
                s12x = s12b
                s12x *= g.b
                a12 = GeoMath.toDegrees(sig12)
                if (area) {
                    // omg12 = lam12 - domg12
                    val sdomg12 = sin(domg12)
                    val cdomg12 = cos(domg12)
                    somg12 = slam12 * cdomg12 - clam12 * sdomg12
                    comg12 = clam12 * cdomg12 + slam12 * sdomg12
                }
            }
        }

        s12 = 0 + s12x // -0 to 0

        if (area) {
            // from Lambda12: sin(alp1) * cos(bet1) = sin(alp0)
            val salp0 = salp1 * cbet1
            val calp0 = hypot(calp1, salp1 * sbet1) // calp0 > 0
            var area12: Double
            if (calp0 != 0.0 && salp0 != 0.0) {
                // from Lambda12: tan(bet) = tan(sig) * cos(alp)
                var ssig1 = sbet1
                var csig1 = calp1 * cbet1
                var ssig2 = sbet2
                var csig2 = calp2 * cbet2
                val k2 = GeoMath.sq(calp0) * g.ep2
                val eps = k2 / (2 * (1 + sqrt(1 + k2)) + k2)
                // the multiplier a^2 * e^2 * cos(alpha0) * sin(alpha0)
                val a4 = GeoMath.sq(g.a) * calp0 * salp0 * g.e2
                GeoMath.norm(p, ssig1, csig1)
                ssig1 = p.first
                csig1 = p.second
                GeoMath.norm(p, ssig2, csig2)
                ssig2 = p.first
                csig2 = p.second
                g.c4f(eps, c4a)
                val b41 = Geodesic.sinCosSeries(false, ssig1, csig1, c4a)
                val b42 = Geodesic.sinCosSeries(false, ssig2, csig2, c4a)
                area12 = a4 * (b42 - b41)
            } else {
                // sig1 and sig2 indeterminate on the equator
                area12 = 0.0
            }

            if (!meridian && somg12 == 2.0) {
                somg12 = sin(omg12)
                comg12 = cos(omg12)
            }

            val alp12: Double
            if (!meridian &&
                comg12 > -0.7071 && // the difference of longitudes not too large
                sbet2 - sbet1 < 1.75 // the difference of latitudes not too large
            ) {
                // tan(Gamma/2) = tan(omg12/2) * (tan(bet1/2)+tan(bet2/2))/(1+tan(bet1/2)*tan(bet2/2)), with
                // tan(x/2) = sin(x)/(1+cos(x))
                val domg12 = 1 + comg12
                val dbet1 = 1 + cbet1
                val dbet2 = 1 + cbet2
                alp12 = 2 * atan2(somg12 * (sbet1 * dbet2 + sbet2 * dbet1), domg12 * (sbet1 * sbet2 + dbet1 * dbet2))
            } else {
                // alp12 = alp2 - alp1, used in atan2 so not normalized
                var salp12 = salp2 * calp1 - calp2 * salp1
                var calp12 = calp2 * calp1 + salp2 * salp1
                // alp1 = +/-180 and alp2 = 0 give salp12 = -0 and alp12 = -180, if the sign of 0 is right: made sure
                if (salp12 == 0.0 && calp12 < 0) {
                    salp12 = Geodesic.TINY * calp1
                    calp12 = -1.0
                }
                alp12 = atan2(salp12, calp12)
            }
            area12 += g.c2 * alp12
            area12 *= swapp * lonsign * latsign
            areaS12 = area12 + 0 // -0 to 0
        }

        // the azimuths, from the canonical form back to the points as given
        if (swapp < 0) {
            var t = salp1
            salp1 = salp2
            salp2 = t
            t = calp1
            calp1 = calp2
            calp2 = t
        }
        salp1 *= swapp * lonsign
        calp1 *= swapp * latsign
        salp2 *= swapp * lonsign
        calp2 *= swapp * latsign
        this.salp1 = salp1
        this.calp1 = calp1
        this.salp2 = salp2
        this.calp2 = calp2
        // in [0, 180]
        this.a12 = a12
    }

    /**
     * GeographicLib's `Lengths`: [s12b] = the distance / b if [distance]; [m12b] = the reduced length / b and [m0] the
     * coefficient of the secular term of the reduced length if [reducedLength].
     */
    private fun lengths(
        eps: Double, sig12: Double,
        ssig1: Double, csig1: Double, dn1: Double,
        ssig2: Double, csig2: Double, dn2: Double,
        distance: Boolean, reducedLength: Boolean,
    ) {
        var m0x = 0.0
        var j12 = 0.0
        var a1 = 0.0
        var a2 = 0.0
        if (distance || reducedLength) {
            a1 = Geodesic.a1m1f(eps)
            Geodesic.c1f(eps, c1a)
            if (reducedLength) {
                a2 = Geodesic.a2m1f(eps)
                Geodesic.c2f(eps, c2a)
                m0x = a1 - a2
                a2 = 1 + a2
            }
            a1 = 1 + a1
        }
        if (distance) {
            val b1 = Geodesic.sinCosSeries(true, ssig2, csig2, c1a) - Geodesic.sinCosSeries(true, ssig1, csig1, c1a)
            // missing a factor of b
            s12b = a1 * (sig12 + b1)
            if (reducedLength) {
                val b2 = Geodesic.sinCosSeries(true, ssig2, csig2, c2a) - Geodesic.sinCosSeries(true, ssig1, csig1, c2a)
                j12 = m0x * sig12 + (a1 * b1 - a2 * b2)
            }
        } else if (reducedLength) {
            // N_C1 >= N_C2
            for (l in 1..Geodesic.N_C2) c2a[l] = a1 * c1a[l] - a2 * c2a[l]
            j12 = m0x * sig12 + (Geodesic.sinCosSeries(true, ssig2, csig2, c2a) - Geodesic.sinCosSeries(true, ssig1, csig1, c2a))
        }
        if (reducedLength) {
            m0 = m0x
            // missing a factor of b; (csig1 * ssig2) and (ssig1 * csig2) in parentheses for an accurate cancellation
            // with coincident points
            m12b = dn2 * (csig1 * ssig2) - dn1 * (ssig1 * csig2) - csig1 * csig2 * j12
        }
    }

    /**
     * GeographicLib's `InverseStart`: a starting point for Newton's method in [startSalp1] and [startCalp1]
     * ([startSig12] = −1); for the lines too short to need it, also [startSalp2], [startCalp2], [startDnm] and the
     * arc length in [startSig12].
     */
    private fun inverseStart(
        sbet1: Double, cbet1: Double, dn1: Double,
        sbet2: Double, cbet2: Double, dn2: Double,
        lam12: Double, slam12: Double, clam12: Double,
    ) {
        val g = geodesic
        startSig12 = -1.0
        startSalp1 = Double.NaN
        startCalp1 = Double.NaN
        startSalp2 = Double.NaN
        startCalp2 = Double.NaN
        startDnm = Double.NaN
        // bet12 = bet2 - bet1 in [0, pi); bet12a = bet2 + bet1 in (-pi, 0]
        val sbet12 = sbet2 * cbet1 - cbet2 * sbet1
        val cbet12 = cbet2 * cbet1 + sbet2 * sbet1
        val sbet12a = sbet2 * cbet1 + cbet2 * sbet1
        val shortline = cbet12 >= 0 && sbet12 < 0.5 && cbet2 * lam12 < 0.5
        var somg12: Double
        var comg12: Double
        if (shortline) {
            var sbetm2 = GeoMath.sq(sbet1 + sbet2)
            // sin((bet1+bet2)/2)^2 = (sbet1 + sbet2)^2 / ((sbet1 + sbet2)^2 + (cbet1 + cbet2)^2)
            sbetm2 /= sbetm2 + GeoMath.sq(cbet1 + cbet2)
            startDnm = sqrt(1 + g.ep2 * sbetm2)
            val omg12 = lam12 / (g.f1 * startDnm)
            somg12 = sin(omg12)
            comg12 = cos(omg12)
        } else {
            somg12 = slam12
            comg12 = clam12
        }

        var salp1 = cbet2 * somg12
        var calp1 = if (comg12 >= 0) sbet12 + cbet2 * sbet1 * GeoMath.sq(somg12) / (1 + comg12)
        else sbet12a - cbet2 * sbet1 * GeoMath.sq(somg12) / (1 - comg12)

        val ssig12 = hypot(salp1, calp1)
        val csig12 = sbet1 * sbet2 + cbet1 * cbet2 * comg12

        if (shortline && ssig12 < g.etol2) {
            // really short lines
            val salp2 = cbet1 * somg12
            val calp2 = sbet12 - cbet1 * sbet2 * (if (comg12 >= 0) GeoMath.sq(somg12) / (1 + comg12) else 1 - comg12)
            GeoMath.norm(p, salp2, calp2)
            startSalp2 = p.first
            startCalp2 = p.second
            startSig12 = atan2(ssig12, csig12)
        } else if (abs(g.n) > 0.1 || // no astroid if too eccentric
            csig12 >= 0 ||
            ssig12 >= 6 * abs(g.n) * PI * GeoMath.sq(cbet1)
        ) {
            // nothing to do: the zeroth-order spherical approximation is good enough
        } else {
            // lam12 and bet2 scaled to x, y, the antipodal point at the origin and the singular point at y = 0, x = -1
            val x: Double
            val y: Double
            val lamscale: Double
            val betscale: Double
            val lam12x = atan2(-slam12, -clam12) // lam12 - pi
            if (g.f >= 0) { // in fact f == 0 does not get here
                // x = dlong, y = dlat
                val k2 = GeoMath.sq(sbet1) * g.ep2
                val eps = k2 / (2 * (1 + sqrt(1 + k2)) + k2)
                lamscale = g.f * cbet1 * g.a3f(eps) * PI
                betscale = lamscale * cbet1
                x = lam12x / lamscale
                y = sbet12a / betscale
            } else {
                // x = dlat, y = dlong
                val cbet12a = cbet2 * cbet1 - sbet2 * sbet1
                val bet12a = atan2(sbet12a, cbet12a)
                // with lon12 = 180, this repeats a calculation of the inverse problem
                lengths(g.n, PI + bet12a, sbet1, -cbet1, dn1, sbet2, cbet2, dn2, distance = false, reducedLength = true)
                val m12b = m12b
                val m0 = m0
                x = -1 + m12b / (cbet1 * cbet2 * m0 * PI)
                betscale = if (x < -0.01) sbet12a / x else -g.f * GeoMath.sq(cbet1) * PI
                lamscale = betscale / cbet1
                y = lam12x / lamscale
            }

            if (y > -Geodesic.TOL1 && x > -1 - Geodesic.XTHRESH) {
                // the strip near the cut
                if (g.f >= 0) {
                    salp1 = minOf(1.0, -x)
                    calp1 = -sqrt(1 - GeoMath.sq(salp1))
                } else {
                    calp1 = maxOf(if (x > -Geodesic.TOL1) 0.0 else -1.0, x)
                    salp1 = sqrt(1 - GeoMath.sq(calp1))
                }
            } else {
                // alp1 estimated by solving the astroid problem: omg12 from the astroid, then alp1 by the spherical
                // formula (fewer Newton iterations than alp1 = theta + pi/2 directly: a mean of 2.12 instead of 2.24);
                // omg12 is near pi, so omg12a = pi - omg12
                val k = astroid(x, y)
                val omg12a = lamscale * (if (g.f >= 0) -x * k / (1 + k) else -y * (1 + k) / k)
                somg12 = sin(omg12a)
                comg12 = -cos(omg12a)
                // the spherical estimate of alp1 updated with omg12 instead of lam12
                salp1 = cbet2 * somg12
                calp1 = sbet12a - cbet2 * sbet1 * GeoMath.sq(somg12) / (1 - comg12)
            }
        }
        // a sanity check on the starting guess (backwards, to let NaN through)
        if (!(salp1 <= 0)) {
            GeoMath.norm(p, salp1, calp1)
            salp1 = p.first
            calp1 = p.second
        } else {
            salp1 = 1.0
            calp1 = 0.0
        }
        startSalp1 = salp1
        startCalp1 = calp1
    }

    /**
     * GeographicLib's `Lambda12`: the difference of longitudes [wLam12] (minus lam120) of the geodesic leaving the
     * first point at the azimuth (salp1, calp1), with what it needs at the second point, and its derivative
     * [wDlam12] if [diffp].
     */
    private fun lambda12(
        sbet1: Double, cbet1: Double, dn1: Double,
        sbet2: Double, cbet2: Double, dn2: Double,
        salp1: Double, calp1: Double,
        slam120: Double, clam120: Double,
        diffp: Boolean,
    ) {
        val g = geodesic
        // the degeneracy of the equatorial line broken (that case was handled before)
        val calp1x = if (sbet1 == 0.0 && calp1 == 0.0) -Geodesic.TINY else calp1

        // sin(alp1) * cos(bet1) = sin(alp0)
        val salp0 = salp1 * cbet1
        val calp0 = hypot(calp1x, salp1 * sbet1) // calp0 > 0

        // tan(bet1) = tan(sig1) * cos(alp1); tan(omg1) = sin(alp0) * tan(sig1) = tan(alp1) * sin(bet1)
        var ssig1 = sbet1
        val somg1 = salp0 * sbet1
        var csig1 = calp1x * cbet1
        val comg1 = csig1
        GeoMath.norm(p, ssig1, csig1)
        ssig1 = p.first
        csig1 = p.second
        // (somg1, comg1) need not be normalized

        // Symmetries enforced when abs(bet2) = -bet1, which can make the Newton iteration singular:
        // sin(alp2) * cos(bet2) = sin(alp0)
        val salp2 = if (cbet2 != cbet1) salp0 / cbet2 else salp1
        // calp2 = sqrt(1 - sq(salp2)) = sqrt(sq(calp0) - sq(sbet2)) / cbet2, rearranged with calp0 (the positive root:
        // alp2 in [0, pi/2])
        val calp2 = if (cbet2 != cbet1 || abs(sbet2) != -sbet1)
            sqrt(GeoMath.sq(calp1x * cbet1) +
                (if (cbet1 < -sbet1) (cbet2 - cbet1) * (cbet1 + cbet2) else (sbet1 - sbet2) * (sbet1 + sbet2))) / cbet2
        else abs(calp1x)
        // tan(bet2) = tan(sig2) * cos(alp2); tan(omg2) = sin(alp0) * tan(sig2)
        var ssig2 = sbet2
        val somg2 = salp0 * sbet2
        var csig2 = calp2 * cbet2
        val comg2 = csig2
        GeoMath.norm(p, ssig2, csig2)
        ssig2 = p.first
        csig2 = p.second

        // sig12 = sig2 - sig1, in [0, pi]
        val sig12 = atan2(maxOf(0.0, csig1 * ssig2 - ssig1 * csig2), csig1 * csig2 + ssig1 * ssig2)

        // omg12 = omg2 - omg1, in [0, pi]
        val somg12 = maxOf(0.0, comg1 * somg2 - somg1 * comg2)
        val comg12 = comg1 * comg2 + somg1 * somg2
        // eta = omg12 - lam120
        val eta = atan2(somg12 * clam120 - comg12 * slam120, comg12 * clam120 + somg12 * slam120)
        val k2 = GeoMath.sq(calp0) * g.ep2
        val eps = k2 / (2 * (1 + sqrt(1 + k2)) + k2)
        g.c3f(eps, c3a)
        val b312 = Geodesic.sinCosSeries(true, ssig2, csig2, c3a) - Geodesic.sinCosSeries(true, ssig1, csig1, c3a)
        val domg12 = -g.f * g.a3f(eps) * salp0 * (sig12 + b312)

        wLam12 = eta + domg12
        wSalp2 = salp2
        wCalp2 = calp2
        wSig12 = sig12
        wSsig1 = ssig1
        wCsig1 = csig1
        wSsig2 = ssig2
        wCsig2 = csig2
        wEps = eps
        wDomg12 = domg12

        if (diffp) {
            if (calp2 == 0.0) {
                wDlam12 = -2 * g.f1 * dn1 / sbet1
            } else {
                lengths(eps, sig12, ssig1, csig1, dn1, ssig2, csig2, dn2, distance = false, reducedLength = true)
                var dlam12 = m12b
                dlam12 *= g.f1 / (calp2 * cbet2)
                wDlam12 = dlam12
            }
        }
    }

    private companion object {
        /**
         * The positive root k of k⁴ + 2k³ − (x² + y² − 1)k² − 2y²k − y² = 0 (GeographicLib's `Astroid`, adapted from
         * its `Geocentric::Reverse`).
         */
        fun astroid(x: Double, y: Double): Double {
            val k: Double
            val p = GeoMath.sq(x)
            val q = GeoMath.sq(y)
            val r = (p + q - 1) / 6
            if (!(q == 0.0 && r <= 0)) {
                // no division by zero when r = 0: the equations for s and t multiplied by r^3 and r
                val s = p * q / 4 // S = r^3 * s
                val r2 = GeoMath.sq(r)
                val r3 = r * r2
                // the discriminant of the quadratic equation for T3, zero on the evolute p^(1/3) + q^(1/3) = 1
                val disc = s * (s + 2 * r3)
                var u = r
                if (disc >= 0) {
                    var t3 = s + r3
                    // the sign of the root chosen to maximize abs(T3), which minimizes the cancellation (the result
                    // is the same, by how T is used in u)
                    t3 += if (t3 < 0) -sqrt(disc) else sqrt(disc) // T3 = (r * t)^3
                    // cbrt returns the real root: cbrt(-8) = -2
                    val t = cbrt(t3) // T = r * t
                    // T can be zero, but then r2 / T -> 0
                    u += t + (if (t != 0.0) r2 / t else 0.0)
                } else {
                    // T is complex, but u is real by its definition
                    val ang = atan2(sqrt(-disc), -(s + r3))
                    // of the three cube roots, the one that avoids cancellation (disc < 0 implies r < 0)
                    u += 2 * r * cos(ang / 3)
                }
                val v = sqrt(GeoMath.sq(u) + q) // positive
                // no loss of accuracy when u < 0
                val uv = if (u < 0) q / (v - u) else u + v // u+v, positive
                val w = (uv - q) / (2 * v) // positive?
                // rearranged to avoid a subtraction; no division by 0: uv > 0, w >= 0
                k = uv / (sqrt(uv + GeoMath.sq(w)) + w) // positive
            } else {
                // q == 0 && r <= 0: y = 0 with |x| <= 1, directly (for y small, the positive root is abs(y)/sqrt(1-x^2))
                k = 0.0
            }
            return k
        }
    }
}
