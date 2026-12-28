/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geometry

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sqrt

/**
 * The geodetic latitude (radians) of the geocentric point at the distance [p] from the axis and the height [z] above
 * the equatorial plane, on the ellipsoid of semi-major axis [a] and squared eccentricity [e2]: the fixed-point
 * iteration φ = atan((z + e² N sin φ) / p), taken on t = tan φ (N sin φ = a t / √(1 + (1 − e²) t²)), so that it needs
 * no trigonometry until its end, and stopped once converged (a few steps from the start t = z / (p (1 − e²))).
 */
internal fun geodeticLatitude(p: Double, z: Double, a: Double, e2: Double): Double {
    if (p == 0.0) return if (z >= 0) PI / 2 else -PI / 2
    var t = z / (p * (1 - e2))
    for (iteration in 0 until 10) {
        val next = (z + e2 * a * t / sqrt(1 + (1 - e2) * t * t)) / p
        val done = abs(next - t) <= 1e-15 * (1 + abs(t))
        t = next
        if (done) break
    }
    return atan(t)
}
