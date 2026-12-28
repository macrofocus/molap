/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

/**
 * The units of duration; the ratio is to the millisecond.
 *
 * @author Luc Girardin
 */
open class Time(name: String, symbol: String, ratio: Double): Unit(name, symbol, ratio) {
    companion object {
        /** The hour (h). */
        val Hour = Time("Hour","h", 3600000.0)
        /** The minute (min). */
        val Minute = Time("Minute", "min", 60000.0)
        /** The second (s). */
        val Second = Time("Second","s", 1000.0)
        /** The millisecond (ms), the base unit. */
        val Millisecond = Time("Millisecond", "ms", 1.0)
    }
}
