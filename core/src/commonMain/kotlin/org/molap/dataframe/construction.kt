/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.IntegerRangeUniqueIndex
import kotlin.reflect.KClass

/**
 * The header of a data frame whose values follow, row after row, after Kotlin DataFrame's
 * `dataFrameOf("name", "age")("Alice", 15, "Bob", 20)`.
 */
fun dataFrameOf(vararg header: String): DataFrameHeader = DataFrameHeader(header.asList())

/** The same for names held in a list: `dataFrameOf(listOf("name", "age"))("Alice", 15, "Bob", 20)`. */
fun dataFrameOf(header: Iterable<String>): DataFrameHeader = DataFrameHeader(header.toList())

/**
 * The names of the columns of a data frame, whose values are then given row after row.
 *
 * @author Luc Girardin
 */
class DataFrameHeader internal constructor(private val names: List<String>) {
    /**
     * A column store of the [values], row after row (as many as a multiple of the columns): each column of the class of
     * its values (Double where integers and decimals mix, Any where other classes do; String if all null).
     */
    operator fun invoke(vararg values: Any?): ColumnStoreDataFrame<Int, String> {
        val k = names.size
        require(k > 0 && values.size % k == 0) { "${values.size} values for ${names.size} columns" }
        val rows = values.size / k
        return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, rows - 1), names.mapIndexed { c, name ->
            val column = List(rows) { values[it * k + c] }
            name to dataColumnOf(commonClass(column), column)
        })
    }
}

/**
 * The class of the values (not null): theirs if they share one, Double for integers and decimals, else Any. In
 * JavaScript, where the classes of numbers are not told apart ([numbersAlike]), a number with the value of an Int is
 * one, so that a column of decimals without fraction (1.0, 2.0) is of Int there.
 */
internal fun commonClass(values: List<Any?>): KClass<*> {
    var type: KClass<*>? = null
    for (v in values) {
        if (v == null) continue
        val c: KClass<*> = when (v) {
            is String -> String::class
            is Double -> if (isInt(v)) Int::class else Double::class
            is Int -> Int::class
            is Long -> Long::class
            is Boolean -> Boolean::class
            else -> v::class
        }
        type = when {
            type == null || type == c -> c
            type in NUMBERS && c in NUMBERS -> Double::class
            else -> return Any::class
        }
    }
    return type ?: String::class
}

private val NUMBERS: Set<KClass<*>> = setOf(Double::class, Int::class, Long::class, Float::class, Short::class, Byte::class)
