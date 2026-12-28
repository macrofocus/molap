/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

/**
 * The units of voltage; the ratio is to the volt.
 *
 * @author Luc Girardin
 */
open class Voltage(name: String, symbol: String, ratio: Double) : Unit(name, symbol, ratio) {
    companion object Factory {
        /** The picovolt (pV). */
        val Picovolt = Voltage("Picovolt", "pV", 1e-12)
        /** The nanovolt (nV). */
        val Nanovolt = Voltage("Nanovolt", "nV", 1e-9)
        /** The microvolt (µV). */
        val Microvolt = Voltage("Microvolt", "µV", 1e-6)
        /** The millivolt (mV). */
        val Millivolt = Voltage("Millivolt", "mV", 1e-3)
        /** The volt (V), the base unit. */
        val Volt = Voltage("Volt", "V", 1.0)
        /** The kilovolt (kV). */
        val Kilovolt = Voltage("Kilovolt", "kV", 1000.0)
        /** The megavolt (MV). */
        val Megavolt = Voltage("Megavolt", "MV", 1000000.0)
        /** The gigavolt (GV). */
        val Gigavolt = Voltage("Gigavolt", "GV", 1000000000.0)
        /** The teravolt (TV). */
        val Teravolt = Voltage("Teravolt", "TV", 1000000000000.0)
        /** The petavolt (PV). */
        val Petavolt = Voltage("Petavolt", "PV", 1000000000000000.0)
    }
}

/** This number of picovolts. */
val Number.Picovolt: Quantity<Voltage> get() = Quantity(this.toDouble(), Voltage.Picovolt)
/** This number of nanovolts. */
val Number.Nanovolt: Quantity<Voltage> get() = Quantity(this.toDouble(), Voltage.Nanovolt)
/** This number of microvolts. */
val Number.Microvolt: Quantity<Voltage> get() = Quantity(this.toDouble(), Voltage.Microvolt)
/** This number of millivolts. */
val Number.Millivolt: Quantity<Voltage> get() = Quantity(this.toDouble(), Voltage.Millivolt)
/** This number of volts. */
val Number.Volt: Quantity<Voltage> get() = Quantity(this.toDouble(), Voltage.Volt)
/** This number of kilovolts. */
val Number.Kilovolt: Quantity<Voltage> get() = Quantity(this.toDouble(), Voltage.Kilovolt)
/** This number of megavolts. */
val Number.Megavolt: Quantity<Voltage> get() = Quantity(this.toDouble(), Voltage.Megavolt)
/** This number of gigavolts. */
val Number.Gigavolt: Quantity<Voltage> get() = Quantity(this.toDouble(), Voltage.Gigavolt)
/** This number of teravolts. */
val Number.Teravolt: Quantity<Voltage> get() = Quantity(this.toDouble(), Voltage.Teravolt)
/** This number of petavolts. */
val Number.Petavolt: Quantity<Voltage> get() = Quantity(this.toDouble(), Voltage.Petavolt)
