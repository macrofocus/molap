/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

/**
 * Apparent or complex power
 *
 * @author Luc Girardin
 */
open class ApparentPower(name: String, symbol: String, ratio: Double) : Unit(name, symbol, ratio) {
    companion object Factory {
        /** The volt-ampere (VA), the base unit. */
        val VoltAmpere = ApparentPower("Volt-ampere", "VA", 1.0)
        /** The kilovolt-ampere (kVA). */
        val KilovoltAmpere = ApparentPower("Kilovolt-ampere", "kVA", 1000.0)
        /** The megavolt-ampere (MVA). */
        val MegavoltAmpere = ApparentPower("Megavolt-ampere", "MVA", 1000000.0)
    }
}

/** This number of volt-amperes. */
val Number.VoltAmpere: Quantity<ApparentPower> get() = Quantity(this.toDouble(), ApparentPower.VoltAmpere)
/** This number of kilovolt-amperes. */
val Number.KilovoltAmpere: Quantity<ApparentPower> get() = Quantity(this.toDouble(), ApparentPower.KilovoltAmpere)
/** This number of megavolt-amperes. */
val Number.MegavoltAmpere: Quantity<ApparentPower> get() = Quantity(this.toDouble(), ApparentPower.MegavoltAmpere)

