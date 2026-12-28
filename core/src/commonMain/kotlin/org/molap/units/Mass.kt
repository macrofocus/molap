/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

/**
 * The units of mass; the ratio is to the gram.
 *
 * @author Luc Girardin
 */
open class Mass(name: String, symbol: String, ratio: Double): Unit(name, symbol, ratio) {
    companion object {
        /** The gram (g), the base unit. */
        val Gram = Mass("Gram","g", 1.0)
        /** The kilogram (kg). */
        val Kilogram = Mass("Kilogram","kg", 1000.0)
        /** The tonne (t). */
        val Tonne = Mass("Tonne", "t", 1000000.0)
    }
}
