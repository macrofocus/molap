/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

/**
 * The unit of the quantities given as a fraction of a base value, as in the analysis of power systems.
 *
 * @author Luc Girardin
 */
open class PerUnit(name: String, symbol: String, ratio: Double) : Unit(name, symbol, ratio) {
    companion object Factory {
        /** The unit of a quantity equal to its base value (pu). */
        val pu = PerUnit("Per-unit", "pu", 1.0)
    }
}

/** This number as a fraction of the base value. */
val Number.pu: Quantity<PerUnit> get() = Quantity(this.toDouble(), PerUnit.pu)

