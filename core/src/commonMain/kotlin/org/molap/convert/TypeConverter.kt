/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.convert

import kotlin.reflect.KClass

/**
 * Converts the values of a column to another type, if all of them can be ([isConvertable]).
 *
 * @author Luc Girardin
 */
interface TypeConverter {
    /** Whether all the values of the [input] can be converted. */
    fun isConvertable(input: Input): Boolean

    /** Writes the converted values of the [input] to the [output]; returns their class. */
    fun convert(input: Input, output: Output): KClass<*>?

    /** The class of the converted values. */
    val type: KClass<*>

    /** The column to convert: its type and its values. */
    interface Input {
        /** The class of the values. */
        fun getType(): KClass<*>

        /** The value of the row at the [index]. */
        fun get(index: Int): Any?

        /** The number of rows. */
        fun size(): Int
    }

    /** Where the converted values are written, with their type. */
    interface Output {
        /** Sets the class of the values written. */
        fun setType(type: KClass<*>?)

        /** Writes the [value] of the row at the [index]. */
        fun set(index: Int, value: Any?)
    }
}
