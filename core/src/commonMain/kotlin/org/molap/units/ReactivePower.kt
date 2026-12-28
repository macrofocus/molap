/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

/**
 * The units of reactive power; the ratio is to the volt-ampere reactive.
 *
 * @author Luc Girardin
 */
open class ReactivePower(name: String, symbol: String, ratio: Double) : Unit(name, symbol, ratio) {
    companion object Factory {
        /** The volt-ampere reactive (var), the base unit. */
        val VoltAmpereReactive = ReactivePower("Volt-ampere reactive", "var", 1.0)
        /** The kilovolt-ampere reactive (kvar). */
        val KilovoltAmpereReactive = ReactivePower("Kilovolt-ampere reactive", "kvar", 1000.0)
        /** The megavolt-ampere reactive (Mvar). */
        val MegavoltAmpereReactive = ReactivePower("Megavolt-ampere reactive", "Mvar", 1000000.0)
    }
}

/** This number of volt-amperes reactive. */
val Number.VoltAmpereReactive: Quantity<ReactivePower> get() = Quantity(this.toDouble(), ReactivePower.VoltAmpereReactive)
/** This number of kilovolt-amperes reactive. */
val Number.KilovoltAmpereReactive: Quantity<ReactivePower> get() = Quantity(this.toDouble(), ReactivePower.KilovoltAmpereReactive)
/** This number of megavolt-amperes reactive. */
val Number.MegavoltAmpereReactive: Quantity<ReactivePower> get() = Quantity(this.toDouble(), ReactivePower.MegavoltAmpereReactive)
