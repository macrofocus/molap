/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

import kotlin.jvm.JvmName
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

// The arguments may be in any unit of their kind (kilowatts, radians): they are computed in the base units, the volt,
// ampere, watt, volt-ampere and var, whose products need no factor

/** The power of a direct [current] under a [voltage]. */
fun power(voltage: Quantity<Voltage>, current: Quantity<Current>, unit: Power = Power.Watt): Quantity<Power> =
    ofBase(voltage.base * current.base, unit)

/** The apparent power of a circuit, from its active power and its phase angle. */
@JvmName("apparentPowerOfPhaseAngle")
fun apparentPower(activePower: Quantity<Power>, phaseAngle: Quantity<Angle>, unit: ApparentPower = ApparentPower.VoltAmpere): Quantity<ApparentPower> =
    ofBase(activePower.base / cos(phaseAngle.radians), unit)

/** The apparent power of a circuit, from its active and its reactive power. */
@JvmName("apparentPowerOfReactivePower")
fun apparentPower(activePower: Quantity<Power>, reactivePower: Quantity<ReactivePower>, unit: ApparentPower = ApparentPower.VoltAmpere): Quantity<ApparentPower> =
    ofBase(hypot(activePower.base, reactivePower.base), unit)

/** The active power of a circuit, from its apparent power and its phase angle. */
fun activePower(apparentPower: Quantity<ApparentPower>, phaseAngle: Quantity<Angle>, unit: Power = Power.Watt): Quantity<Power> =
    ofBase(apparentPower.base * cos(phaseAngle.radians), unit)

/** The reactive power of a circuit, from its apparent power and its phase angle. */
fun reactivePower(apparentPower: Quantity<ApparentPower>, phaseAngle: Quantity<Angle>, unit: ReactivePower = ReactivePower.VoltAmpereReactive): Quantity<ReactivePower> =
    ofBase(apparentPower.base * sin(phaseAngle.radians), unit)

/** The power factor of a circuit, the cosine of its phase angle. */
fun powerFactor(phaseAngle: Quantity<Angle>): Double = cos(phaseAngle.radians)

private val Quantity<*>.base: Double get() = unit.convertToBaseUnit(amount)

private val Quantity<Angle>.radians: Double get() = into(Angle.Radian).amount

private fun <T: Unit> ofBase(amount: Double, unit: T) = Quantity(unit.convertFromBaseUnit(amount), unit)
