/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import java.awt.Color
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** The colours of HSB against those of java.awt.Color. */
class ColorLibTest {
    private fun check(h: Float, s: Float, b: Float) =
        assertEquals(Color.HSBtoRGB(h, s, b).toUInt().toString(16), ColorLib.hsbToRgb(h, s, b).toUInt().toString(16), "$h $s $b")

    @Test
    fun hsbAsAwt() {
        for (h in -12..24) for (s in 0..4) for (b in 0..4) check(h / 12f, s / 4f, b / 4f)
        val random = Random(42)
        repeat(1_000_000) { check(random.nextFloat() * 4 - 2, random.nextFloat(), random.nextFloat()) }
    }

    /** A hue so little below 0 that its fraction rounds to 1 is red, as 0 is (black in java.awt.Color). */
    @Test
    fun hueJustBelowZero() = assertEquals(ColorLib.hsbToRgb(0f, 1f, 1f), ColorLib.hsbToRgb(-1e-10f, 1f, 1f))
}
