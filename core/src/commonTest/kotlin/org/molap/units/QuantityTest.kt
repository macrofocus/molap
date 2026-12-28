/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class QuantityTest {
    @Test
    fun ratios() {
        assertEquals(60.0, (1 into Time.Hour).into(Time.Minute).amount)
        assertEquals(3600.0, (1 into Time.Hour).into(Time.Second).amount)
        assertEquals(1000.0, (1 into Time.Second).into(Time.Millisecond).amount)
        assertEquals(1 into Distance.Meter, 100 into Distance.Centimeter)
        assertEquals(1 into Distance.Meter, 1000 into Distance.Millimeter)
        assertEquals(1 into Distance.Kilometer, 1000 into Distance.Meter)
        assertEquals(1 into Distance.Mile, 1.609344 into Distance.Kilometer)
        assertEquals(1 into Mass.Tonne, 1000 into Mass.Kilogram)
        assertEquals(1.Ampere, 2997924580.Statampere)
    }

    /** Each prefix is a thousand times the one before it. */
    @Test
    fun prefixes() {
        val powers = listOf(1.Picowatt, 1.Nanowatt, 1.Microwatt, 1.Milliwatt, 1.Watt, 1.Kilowatt, 1.Megawatt, 1.Gigawatt, 1.Terawatt, 1.Petawatt)
        powers.zipWithNext().forEach { (a, b) -> assertEquals(b, a * 1000) }
        val voltages = listOf(1.Picovolt, 1.Nanovolt, 1.Microvolt, 1.Millivolt, 1.Volt, 1.Kilovolt, 1.Megavolt, 1.Gigavolt, 1.Teravolt, 1.Petavolt)
        voltages.zipWithNext().forEach { (a, b) -> assertEquals(b, a * 1000) }
        assertEquals("Watt", Power.Watt.name)
    }

    @Test
    fun equalQuantitiesHaveTheSameHash() {
        for ((a, b) in listOf(
            (1 into Distance.Kilometer) to (1000 into Distance.Meter),
            (0.3 into Distance.Meter) to ((0.1 into Distance.Meter) + (0.2 into Distance.Meter)),
            (100.Kilowatt.into(Power.Horsepower)).let { it to 100000.Watt },
            0.0.Watt to (-0.0).Kilowatt,
            Double.NaN.Watt to Double.NaN.Watt,
            Double.MAX_VALUE.Watt to Double.MAX_VALUE.Watt,
            (-5).Volt to (-5000).Millivolt,
        )) {
            assertEquals(a, b)
            assertEquals(a.hashCode(), b.hashCode(), "$a and $b")
            assertEquals(0, compareTo(a, b), "$a and $b")
        }
        assertEquals(1, setOf(1 into Distance.Kilometer, 1000 into Distance.Meter).size)
        assertEquals(1000, (1..1000).map { it.Watt.hashCode() }.toSet().size)
    }

    @Test
    fun smallQuantitiesDiffer() {
        assertNotEquals(1.Picowatt, 2.Picowatt)
        assertNotEquals(0.Picowatt, 1.Picowatt)
        assertNotEquals(1.Watt, 1.000000001.Watt)
    }

    @Test
    fun comparison() {
        assertTrue(1.Picowatt < 2.Picowatt)
        assertTrue(999.Watt < 1.Kilowatt)
        assertTrue((-2).Kilowatt < (-1).Watt)
        assertEquals(listOf(1.Watt, 1.Kilowatt, 1.Megawatt), listOf(1.Megawatt, 1.Watt, 1.Kilowatt).sorted())
    }

    @Test
    fun arithmetic() {
        assertEquals(1500.Watt, 1.Kilowatt + 500.Watt)
        assertEquals("0.5 kW", (1.Kilowatt - 500.Watt).toString())
        assertEquals(2.0, 1.Kilowatt / 500.Watt)
        assertEquals("7.3 kW", 7.3.Kilowatt.into(Power.Kilowatt).toString())
    }

    @Test
    fun compoundUnits() {
        val speed = (37.8 into Distance.Kilometer) / (1 into Time.Hour)
        assertEquals("37.8 km/h", speed.toString())
        assertEquals((10.5 into Distance.Meter) / (1 into Time.Second), speed)
        assertEquals(Distance.Kilometer / Time.Hour, Distance.Kilometer / Time.Hour)
        assertNotEquals<Unit>(Distance.Meter / Time.Second, Distance.Kilometer / Time.Hour)
        // the ratio alone does not make two quotients the same
        assertNotEquals<Any>((1 into Distance.Meter) / (1 into Mass.Gram), 1.Volt / 1.Ampere)
        assertNotEquals<Any>(1.Volt * 1.Ampere, 1.Volt / 1.Ampere)
        assertEquals("m/(s.s)", (Distance.Meter / (Time.Second * Time.Second)).symbol)
        assertEquals("m/s.g", (Distance.Meter / Time.Second * Mass.Gram).symbol)
    }

    @Suppress("UNCHECKED_CAST")
    private fun compareTo(a: Quantity<*>, b: Quantity<*>) = (a as Quantity<Unit>).compareTo(b as Quantity<Unit>)
}
