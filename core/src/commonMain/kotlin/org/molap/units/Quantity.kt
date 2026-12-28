/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

/**
 * A quantity with a unit type
 *
 * @author Luc Girardin
 */
class Quantity<T: Unit>(val amount: Double, val unit: T): Comparable<Quantity<T>> {
    /**
     * Convert this type into another compatible type.
     * Type must share parent
     * (eg Mile into Kilometer, because they both are made from Distance)
     */
    infix fun <A: T> into(unit: A): Quantity<A> {
        if (unit == this.unit) return Quantity(amount, unit)
        val baseUnit = this.unit.convertToBaseUnit(amount)
        return Quantity(unit.convertFromBaseUnit(baseUnit), unit)
    }

    /**
     * Add another compatible quantity to this one
     */
    operator fun plus(quantity: Quantity<T>): Quantity<T> {
        val converted = quantity.into(unit).amount
        return Quantity(this.amount + converted, this.unit)
    }

    /**
     * Subtract a compatible quantity from this one
     */
    operator fun minus(quantity: Quantity<T>): Quantity<T> {
        val converted = quantity.into(unit).amount
        return Quantity(this.amount - converted, this.unit)
    }

    /**
     * Divide this by another compatible quantity, gives back a ratio of the sizes
     */
    operator fun div(other: Quantity<T>) = unit.convertToBaseUnit(amount) / other.unit.convertToBaseUnit(other.amount)

    /**
     * Divide this by an incompatible quantity, creating a Quantity<QuotientUnit<T, R>>
     */
    operator fun <R: Unit> div(quantity: Quantity<R>) = Quantity(amount / quantity.amount, unit / quantity.unit)

    /**
     * Multiply this by a quantity to get a product quantity, Quantity<ProductUnit<T, R>>
     */
    operator fun <R: Unit> times(quantity: Quantity<R>) = Quantity(amount * quantity.amount, unit * quantity.unit)

    /**
     * Multiply this by a scalar value, used for things like "double this distance",
     * "1.5 times the speed", etc
     */
    operator fun times(other: Number) = Quantity(amount * other.toDouble(), unit)

    /**
     * Divide this by a scalar, used for things like "halve the speed"
     */
    operator fun div(other: Number) = Quantity(amount / other.toDouble(), unit)

    /** The amount in the base unit of its kind, without the last bits, those that a conversion changes. */
    private val comparable: Double get() = withoutLastBits(unit.convertToBaseUnit(amount))

    /**
     * Compare this value with another quantity - which must have the same type.
     * Units are converted before comparison; those that [equals] finds equal compare as 0
     */
    override fun compareTo(other: Quantity<T>): Int = comparable.compareTo(other.comparable)

    /**
     * Whether [other] is the same quantity, in the same unit or another of its kind (1 km and 1000 m): the amounts are
     * compared in the base unit, to about 12 significant digits, as the conversions round them.
     */
    override fun equals(other: Any?): Boolean =
        this === other || (other is Quantity<*> && other.unit.kind == unit.kind && comparable.equals(other.comparable))

    override fun hashCode(): Int = comparable.hashCode()

    override fun toString(): String {
        return "$amount ${unit.symbol}"
    }
}

/** The bits left out of the 52 of the fraction of a Double: 40 are left, about 12 significant digits. */
private const val LAST_BITS = 12

/**
 * [value] rounded to the nearest whose [LAST_BITS] last bits are 0. Rounding both sides, rather than comparing their
 * difference with a tolerance, keeps equals transitive and hashCode the same for equal quantities, at every scale.
 */
private fun withoutLastBits(value: Double): Double {
    // -0.0 as 0.0
    if (value == 0.0) return 0.0
    if (value.isNaN() || value.isInfinite()) return value
    // as an integer: a carry out of the fraction goes into the exponent, which is the next Double
    val rounded = Double.fromBits((value.toBits() + (1L shl (LAST_BITS - 1))) and (-1L shl LAST_BITS))
    return if (rounded.isInfinite()) value else rounded
}

/**
 * Helpers for converting numbers into quantities
 */
infix fun <T: Unit> Number.into(unit: T) = Quantity(this.toDouble(), unit)
/** This number of the [unit]: `5 * Distance.Meter`. */
operator fun <T: Unit> Number.times(unit: T) = this into unit
/** The number [value] of this unit: `Distance.Meter * 5`. */
operator fun <T: Unit> T.times(value: Number) = value into this
/** The number [value] of this unit: `Distance.Meter(5)`. */
operator fun <T: Unit> T.invoke(value: Number) = value into this
/**
 * Inverse of Quantity.times(value: Number)
 * There is no division, for lack of a reciprocal unit
 */
operator fun <T: Unit> Number.times(quantity: Quantity<T>) = quantity * this
