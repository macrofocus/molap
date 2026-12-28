/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.convert

/**
 * Finds the type of the values of a column, texts mostly, and converts them to it. Returns whether the column changed.
 *
 * @author Luc Girardin
 */
interface AutoConverter {
    /**
     * Converts the values of the [input] into the [output], if they are all of a type that is found; returns whether
     * they were.
     */
    fun convert(input: TypeConverter.Input, output: TypeConverter.Output): Boolean
}
