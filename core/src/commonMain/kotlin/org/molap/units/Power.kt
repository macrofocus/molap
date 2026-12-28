/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

/**
 * The units of power; the ratio is to the watt.
 *
 * @author Luc Girardin
 */
open class Power(name: String, symbol: String, ratio: Double) : Unit(name, symbol, ratio) {
    companion object Factory {
        /** The picowatt (pW). */
        val Picowatt = Power("Picowatt", "pW", 1e-12)
        /** The nanowatt (nW). */
        val Nanowatt = Power("Nanowatt", "nW", 1e-9)
        /** The microwatt (µW). */
        val Microwatt = Power("Microwatt", "µW", 1e-6)
        /** The milliwatt (mW). */
        val Milliwatt = Power("Milliwatt", "mW", 1e-3)
        /** The watt (W), the base unit. */
        val Watt = Power("Watt", "W", 1.0)
        /** The kilowatt (kW). */
        val Kilowatt = Power("Kilowatt", "kW", 1000.0)
        /** The megawatt (MW). */
        val Megawatt = Power("Megawatt", "MW", 1000000.0)
        /** The gigawatt (GW). */
        val Gigawatt = Power("Gigawatt", "GW", 1000000000.0)
        /** The terawatt (TW). */
        val Terawatt = Power("Terawatt", "TW", 1000000000000.0)
        /** The petawatt (PW). */
        val Petawatt = Power("Petawatt", "PW", 1000000000000000.0)
        /** The metric horsepower (hp(M)). */
        val Horsepower = Power("Metric horsepower", "hp(M)", 735.49875)
    }
}

/** This number of picowatts. */
val Number.Picowatt: Quantity<Power> get() = Quantity(this.toDouble(), Power.Picowatt)
/** This number of nanowatts. */
val Number.Nanowatt: Quantity<Power> get() = Quantity(this.toDouble(), Power.Nanowatt)
/** This number of microwatts. */
val Number.Microwatt: Quantity<Power> get() = Quantity(this.toDouble(), Power.Microwatt)
/** This number of milliwatts. */
val Number.Milliwatt: Quantity<Power> get() = Quantity(this.toDouble(), Power.Milliwatt)
/** This number of watts. */
val Number.Watt: Quantity<Power> get() = Quantity(this.toDouble(), Power.Watt)
/** This number of kilowatts. */
val Number.Kilowatt: Quantity<Power> get() = Quantity(this.toDouble(), Power.Kilowatt)
/** This number of megawatts. */
val Number.Megawatt: Quantity<Power> get() = Quantity(this.toDouble(), Power.Megawatt)
/** This number of gigawatts. */
val Number.Gigawatt: Quantity<Power> get() = Quantity(this.toDouble(), Power.Gigawatt)
/** This number of terawatts. */
val Number.Terawatt: Quantity<Power> get() = Quantity(this.toDouble(), Power.Terawatt)
/** This number of petawatts. */
val Number.Petawatt: Quantity<Power> get() = Quantity(this.toDouble(), Power.Petawatt)
/** This number of metric horsepower. */
val Number.Horsepower: Quantity<Power> get() = Quantity(this.toDouble(), Power.Horsepower)
