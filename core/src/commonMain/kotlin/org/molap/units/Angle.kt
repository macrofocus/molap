/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units


/**
 * The units of angle; the ratio is to the degree.
 *
 * @author Luc Girardin
 */
open class Angle(name: String, symbol: String, ratio: Double) : Unit(name, symbol, ratio) {
    companion object Factory {
        /** The degree (°), the base unit. */
        val Degree = Angle("Degree", "°", 1.0)
        /** The radian (rad). */
        val Radian = Angle("Radian", "rad", (180.0 / kotlin.math.PI))
    }
}

/** This number of degrees. */
val Number.Degree: Quantity<Angle> get() = Quantity(this.toDouble(), Angle.Degree)
/** This number of radians. */
val Number.Radian: Quantity<Angle> get() = Quantity(this.toDouble(), Angle.Radian)
