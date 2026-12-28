/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

/**
 * The units of distance; the ratio is to the metre.
 *
 * @author Luc Girardin
 */
open class Distance(name: String, symbol: String, ratio: Double): Unit(name, symbol, ratio) {
    companion object {
        /** The mile (mi). */
        val Mile = Distance("Mile","mi", 1609.344)
        /** The kilometre (km). */
        val Kilometer = Distance("Kilometer","km", 1000.0)
        /** The metre (m), the base unit. */
        val Meter = Distance("Meter", "m", 1.0)
        /** The centimetre (cm). */
        val Centimeter = Distance("Centimeter", "cm", 0.01)
        /** The millimetre (mm). */
        val Millimeter = Distance("Millimeter", "mm", 0.001)
    }
}
