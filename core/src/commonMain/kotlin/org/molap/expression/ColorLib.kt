/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 *
 * Ported from prefuse, Copyright (c) 2004-2011 Regents of the University of California (BSD licence), and modified:
 * see THIRD-PARTY-NOTICES.txt.
 */
package org.molap.expression

import kotlin.math.floor

/**
 * Color math on packed ARGB integers (`0xAARRGGBB`), as in prefuse's ColorLib.
 *
 * @author Luc Girardin
 */
object ColorLib {
    /** What a hexadecimal colour can start with. */
    const val HEX_PREFIX: Char = '#'

    /** The opaque colour of these components, from 0 to 255. */
    fun rgb(r: Int, g: Int, b: Int): Int = rgba(r, g, b, 255)

    /** The opaque gray [v], from 0 to 255. */
    fun gray(v: Int): Int = rgba(v, v, v, 255)

    /** The gray [v] with the opacity [a], from 0 to 255. */
    fun gray(v: Int, a: Int): Int = rgba(v, v, v, a)

    /** Parses a hexadecimal color code such as `#FF0000` or `80FF0000` (with leading alpha). */
    fun hex(code: String): Int {
        val hex = if (code.isNotEmpty() && code[0] == HEX_PREFIX) code.substring(1) else code
        return if (hex.length > 6) {
            setAlpha(hex.substring(2).toInt(16), hex.substring(0, 2).toInt(16))
        } else {
            setAlpha(hex.toInt(16), 255)
        }
    }

    /** The colour of these components, from 0 to 255. */
    fun rgba(r: Int, g: Int, b: Int, a: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    /** The colour of these components, from 0 to 1. */
    fun rgba(r: Float, g: Float, b: Float, a: Float): Int =
        rgba((r * 255 + 0.5).toInt(), (g * 255 + 0.5).toInt(), (b * 255 + 0.5).toInt(), (a * 255 + 0.5).toInt())

    /** The red component of the [color], from 0 to 255. */
    fun red(color: Int): Int = (color shr 16) and 0xFF

    /** The green component of the [color], from 0 to 255. */
    fun green(color: Int): Int = (color shr 8) and 0xFF

    /** The blue component of the [color], from 0 to 255. */
    fun blue(color: Int): Int = color and 0xFF

    /** The opacity of the [color], from 0 to 255. */
    fun alpha(color: Int): Int = (color shr 24) and 0xFF

    /** The colour [c] with the opacity [alpha], from 0 to 255. */
    fun setAlpha(c: Int, alpha: Int): Int = rgba(red(c), green(c), blue(c), alpha)

    /**
     * The opaque colour of this hue (around the circle, from 0 to 1: its fraction only), saturation and brightness (from
     * 0 to 1).
     *
     * The circle has six sectors, from red to yellow, green, cyan, blue, magenta and back. Each component is whole over
     * two of them, goes down over the next, is out over two, and comes up over the last: green as red two sectors
     * later, blue four. Of a component that is out, the saturation is taken off.
     */
    fun hsbToRgb(hue: Float, saturation: Float, brightness: Float): Int {
        val position = (hue - floor(hue)) * 6f
        val sector = position.toInt()
        val within = position - sector
        fun component(sector: Int): Int {
            val out = when (sector % 6) {
                0, 5 -> 0f
                1 -> within
                4 -> 1f - within
                else -> 1f
            }
            return (brightness * (1f - saturation * out) * 255f + 0.5f).toInt()
        }
        return rgb(component(sector), component(sector + 4), component(sector + 2))
    }

    /** The opaque colour of this hue, saturation and brightness, from 0 to 1. */
    fun hsb(h: Float, s: Float, b: Float): Int = hsbToRgb(h, s, b)

    /** The colour of this hue, saturation, brightness and opacity, from 0 to 1. */
    fun hsba(h: Float, s: Float, b: Float, a: Float): Int = setAlpha(hsbToRgb(h, s, b), (a * 255 + 0.5).toInt() and 0xFF)

    /** Linearly interpolates between [c1] and [c2] (including alpha); [frac] = 0 gives [c1], 1 gives [c2]. */
    fun interp(c1: Int, c2: Int, frac: Double): Int {
        val ifrac = 1 - frac
        return rgba(
            TypeLib.round(frac * red(c2) + ifrac * red(c1)).toInt(),
            TypeLib.round(frac * green(c2) + ifrac * green(c1)).toInt(),
            TypeLib.round(frac * blue(c2) + ifrac * blue(c1)).toInt(),
            TypeLib.round(frac * alpha(c2) + ifrac * alpha(c1)).toInt(),
        )
    }
}
