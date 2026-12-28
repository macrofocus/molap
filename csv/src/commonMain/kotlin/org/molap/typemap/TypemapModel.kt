/*
 * Copyright (c) 2024 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.typemap

import kotlin.reflect.KClass

/**
 * The types that the columns of a delimited text may be declared with: the class and the [Builder] of each, by its
 * name.
 *
 * @author Luc Girardin
 */
interface TypemapModel {
    /** The builder of the [type], null if there is none. */
    fun findBuilder(type: String?): Builder<*>?

    /** The builder of the [type], a name with its format in brackets if it has one; null if there is none. */
    @Throws(Exception::class)
    fun getBuilder(type: String?): Builder<*>?

    /** The class of the values of the [type]. */
    @Throws(Exception::class)
    fun getClass(type: String?): KClass<*>?

    /** The name of the type of a class. */
    fun getType(cl: KClass<*>?): String?

    /** The name of the type at the [index], from 0. */
    fun getType(index: Int): String?

    /** The number of types. */
    val typeCount: Int

    /** Declares a class under the name [type]; [DefaultTypemapModel] does not support it. */
    fun addMapping(type: String?, cl: KClass<*>?)
}

/**
 * Creates the [Builder]s of a type, for a format (null for the default one).
 *
 * @author Luc Girardin
 */
interface BuilderFactory<N> {
    /** A builder that reads the [format], or the default one if null. */
    fun create(format: String?): Builder<N>?

    /** The name of the type. */
    val name: String?

    /** The class of the values. */
    val type: KClass<*>?
}

/**
 * Reads the values of a type from their text, or throws an [InvalidValueException].
 *
 * @author Luc Girardin
 */
interface Builder<N> {
    /** The value that the text [value] stands for. */
    @Throws(InvalidValueException::class)
    fun create(value: String?): N

    /** The name of the type. */
    val name: String?

    /** The class of the values. */
    val type: KClass<*>?
}
