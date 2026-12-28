/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

/**
 * A unit of measure: [ratio] is how many base units of its kind (the one whose ratio is 1, such as the metre of the
 * distances) make one of it. The kind is the class: the units of a class convert into one another.
 *
 * @author Luc Girardin
 */
abstract class Unit(val name: String, val symbol: String, val ratio: Double) {
    /** What the unit measures: equal for the units that convert into one another. */
    internal open val kind: Any get() = this::class

    /** The [amount] of this unit in base units. */
    fun convertToBaseUnit(amount: Double) = amount * ratio
    /** The [amount] of base units in this unit. */
    fun convertFromBaseUnit(amount: Double) = amount / ratio

    /** Whether [other] is the same unit: a unit made twice by a division or a multiplication (Meter / Second) is. */
    override fun equals(other: Any?): Boolean =
        this === other || (other is Unit && symbol == other.symbol && ratio == other.ratio && kind == other.kind)

    override fun hashCode(): Int = 31 * symbol.hashCode() + ratio.hashCode()

    override fun toString() = symbol
}

/**
 * The unit of a division, A/B
 *
 * @author Luc Girardin
 */
class QuotientUnit<A: Unit, B: Unit>(a: A, b: B):
    Unit("${a.name}/${factor(b, b.name)}", "${a.symbol}/${factor(b, b.symbol)}", a.ratio / b.ratio) {
    override val kind: Any = listOf("/", a.kind, b.kind)
}

/**
 * Creates a QuotientUnit using the division operator, eg Mile / Hour
 */
operator fun <A: Unit, B: Unit> A.div(other: B) = QuotientUnit(this, other)

/**
 * The unit of a multiplication, A.B
 *
 * @author Luc Girardin
 */
class ProductUnit<A: Unit, B: Unit>(a: A, b: B):
    Unit("${a.name}.${factor(b, b.name)}", "${a.symbol}.${factor(b, b.symbol)}", a.ratio * b.ratio) {
    override val kind: Any = listOf(".", a.kind, b.kind)
}

/**
 * Create a ProductUnit using multiplication operator, eg Meter * Meter for area
 */
operator fun <A: Unit, B: Unit> A.times(other: B) = ProductUnit(this, other)

/** The [text] of a [unit] after a / or a point: in parentheses if it has one itself, as m/(s.s) is not m/s.s. */
private fun factor(unit: Unit, text: String) = if (unit is QuotientUnit<*, *> || unit is ProductUnit<*, *>) "($text)" else text
