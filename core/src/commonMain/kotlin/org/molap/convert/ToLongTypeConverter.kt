/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.convert

import kotlin.reflect.KClass

/**
 * Reads a column of texts as integers of 64 bits: those too large for [ToIntegerTypeConverter], such as identifiers,
 * whose digits a Double would not all keep.
 *
 * @author Luc Girardin
 */
class ToLongTypeConverter : TypeConverter {
    override fun isConvertable(input: TypeConverter.Input): Boolean {
        if (input.getType() == Long::class) return false
        var allNull = true
        for (row in 0..<input.size()) {
            when (val v = input.get(row)) {
                null, is Long -> {}
                is String -> {
                    val s = v.trim { it <= ' ' }
                    if (s != "") {
                        allNull = false
                        if (s.toLongOrNull() == null) return false
                    }
                }
                else -> return false
            }
        }
        return !allNull
    }

    override fun convert(input: TypeConverter.Input, output: TypeConverter.Output): KClass<*> {
        for (row in 0..<input.size()) {
            val v = input.get(row)
            // blank texts null
            if (v != null && v !is Long) output.set(row, (v as? String)?.trim { it <= ' ' }?.toLongOrNull())
        }
        return Long::class
    }

    override val type: KClass<*>
        get() = Long::class
}
