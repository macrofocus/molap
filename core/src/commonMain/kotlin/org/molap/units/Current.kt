/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

/**
 * The units of electric current; the ratio is to the ampere.
 *
 * @author Luc Girardin
 */
open class Current(name: String, symbol: String, ratio: Double) : Unit(name, symbol, ratio) {
    companion object Factory {
        /** The ampere (A), the base unit. */
        val Ampere = Current("Ampere", "A", 1.0)
        /** 10 / c, with the speed of light c in cm/s */
        val Statampere = Current("Statampere", "statA", 10.0 / 29979245800.0)
    }
}

/** This number of amperes. */
val Number.Ampere: Quantity<Current> get() = Quantity(this.toDouble(), Current.Ampere)
/** This number of statamperes. */
val Number.Statampere: Quantity<Current> get() = Quantity(this.toDouble(), Current.Statampere)
