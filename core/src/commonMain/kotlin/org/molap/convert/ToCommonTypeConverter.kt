/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.convert

import kotlin.reflect.KClass

/**
 * Finds the class that all the values of a column share ([common]), Any if they share none.
 *
 * @author Luc Girardin
 */
class ToCommonTypeConverter : TypeConverter {
    /** The class shared by the values, found by [isConvertable]. */
    var common: KClass<*> = Any::class

    override fun isConvertable(input: TypeConverter.Input): Boolean {
        var allNull = true
        common = Any::class
        for (row in 0..<input.size()) {
            val v: Any? = input.get(row)
            if (v != null) {
                if (common == Any::class) {
                    common = v::class
                    allNull = false
                } else {
                    if (common != v::class) {
                        common = Any::class
                        break
                    }
                }
            }
        }

        if (!allNull && common != input.getType() && common != Any::class) {
            return true
        } else {
            common = input.getType()
            return false
        }
    }

    override fun convert(input: TypeConverter.Input, output: TypeConverter.Output): KClass<*>? {
        for (row in 0..<input.size()) {
            val v: Any? = input.get(row)
            output.set(row, v)
        }

        return common
    }

    override val type: KClass<*>
        get() = common
}
