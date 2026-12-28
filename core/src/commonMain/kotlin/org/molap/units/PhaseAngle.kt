/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units


/**
 * The units of phase angle, that between the voltage and the current of an alternating current circuit for example.
 *
 * @author Luc Girardin
 */
class PhaseAngle(name: String, symbol: String, ratio: Double) : Angle(name, symbol, ratio) {
    companion object Factory {
        /** The degree (°), the base unit. */
        val Degree = PhaseAngle("Degree", "°", 1.0)
        /** The radian (rad). */
        val Radian = PhaseAngle("Radian", "rad", (180.0 / kotlin.math.PI))
    }
}

/** This number of degrees, as a phase angle. */
val Number.PhaseDegree: Quantity<PhaseAngle> get() = Quantity(this.toDouble(), PhaseAngle.Degree)
/** This number of radians, as a phase angle. */
val Number.PhaseRadian: Quantity<PhaseAngle> get() = Quantity(this.toDouble(), PhaseAngle.Radian)
