/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

import org.molap.dataframe.BooleanColumn
import org.molap.dataframe.ColumnSlice
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.NullMask
import org.molap.dataframe.StillFrame
import org.molap.dataframe.columnSlice
import org.molap.dataframe.doubleChunks
import org.molap.dataframe.filterRows
import org.molap.dataframe.groups
import org.molap.dataframe.longsAreObjects
import org.molap.dataframe.overChunks
import org.molap.dataframe.readValues
import org.molap.dataframe.withComputedColumn
import org.molap.subset.RangeOrder
import kotlin.math.floor
import kotlin.reflect.KClass

/**
 * This data frame, to group, match or sort its rows by the [columns] now: with their numbers that are equal in SQL the same, which are
 * apart in the groups, joins and sorts of data frames. A 0.0 for each -0.0, and in a column of numbers of several classes each as
 * [exactly] gives it, as in the columns [matched], whatever they hold, to match them with those of another data frame. This one itself
 * if there is nothing to do, as nearly always.
 */
internal fun AnyFrame.withEqualNumbers(columns: List<String>, matched: Set<String> = emptySet()): AnyFrame {
    // one of the moment, without listeners that a view would leave on what changes
    var frame: AnyFrame? = null
    for (column in columns.distinct()) {
        val type = getColumnClass(column)
        val slice = columnSlice(column)
        val isOpen = isOpenToNumbers(type)
        val isMatched = column in matched && (isOpen || type in SqlTranslator.NUMBERS)
        val classes = if (isOpen && !isMatched) numberClasses(slice, column) else 0
        val isExact = isMatched || isSeveral(classes)
        if (!isExact && (!mayHoldDoubles(type) || (isOpen && classes and (DOUBLES or FLOATS) == 0) || (slice != null && !hasSignedZero(slice)))) continue
        frame = (frame ?: StillFrame(this).anyFrame()).withComputedColumn(column, if (isExact) Any::class else type) { df ->
            val values = df.columnSlice(column)
            val doubles = values?.column as? DoubleColumn
            val addresses = values?.addresses
            if (values != null && values.column is DictionaryColumn<*>) recoded(values, values.column, if (isExact) Any::class else type) { if (isExact) exactly(it) else unsigned(it) }
            else if (isExact) DataColumnBuilder(Any::class, df.rowCount, lenient = true).apply { for (v in df.readValues(column)) add(exactly(v)) }.build()
            else if (doubles != null && addresses == null) DoubleColumn(DoubleArray(doubles.values.size) { doubles.values[it] + 0.0 }, doubles.nulls)
            else if (doubles != null && addresses != null) DoubleColumn(
                DoubleArray(addresses.size) { i -> addresses[i].let { if (it < 0) 0.0 else doubles.values[it] + 0.0 } },
                NullMask.of(addresses.size) { i -> values.isNull(i) },
            )
            else DataColumnBuilder(type, df.rowCount, lenient = true).apply {
                for (v in df.readValues(column)) add(unsigned(v))
            }.build()
        }.anyFrame()
    }
    return frame ?: this
}

/** The values of the [slice] of the [column] as [change] makes them, each once in the dictionary, which then is of the class [type]. */
private fun recoded(slice: ColumnSlice, column: DictionaryColumn<*>, type: KClass<*>, change: (Any?) -> Any?): DictionaryColumn<*> {
    val places = HashMap<Any?, Int>()
    val dictionary = ArrayList<Any?>()
    val codes = IntArray(column.dictionary.size) { code -> change(column.dictionary[code]).let { value -> places.getOrPut(value) { dictionary.add(value); dictionary.size - 1 } } }
    return DictionaryColumn(IntArray(slice.size) { i ->
        val address = slice.address(i)
        val code = if (address < 0) -1 else column.codes[address]
        if (code < 0) -1 else codes[code]
    }, dictionary, type)
}

/** The [value], 0.0 of -0.0. */
private fun unsigned(value: Any?): Any? = if (isSignedZero(value)) (if (value is Double) 0.0 else 0f) else value

/** The [value], a whole number as a Long and another one as a Double, so that numbers of the same value are equal. */
internal fun exactly(value: Any?): Any? = when (value) {
    is Long -> value
    // before the whole numbers: in JavaScript any number but a Long is an Int, 2.5 too
    is Double, is Float -> (value as Number).toDouble().let { if (it == floor(it) && it >= -LONGS && it < LONGS) it.toLong() else it }
    is Int, is Short, is Byte -> (value as Number).toLong()
    else -> value
}

/** 2 to the power of 63: every whole Double from the negative of it to below it is that of a Long. */
private const val LONGS = 9223372036854775808.0

/** Whether a column of the class [type] can hold numbers of several classes. */
internal fun isOpenToNumbers(type: KClass<*>): Boolean = type == Number::class || RangeOrder.isOpen(type)

private const val DOUBLES = 1
private const val FLOATS = 2

/** Whether there are several among the [classes] of numbers. */
private fun isSeveral(classes: Int): Boolean = classes and (classes - 1) != 0

/** The classes of the numbers in the [column], which is the [slice] if it is in memory, a bit for each; looked for up to a second one. */
private fun AnyFrame.numberClasses(slice: ColumnSlice?, column: String): Int {
    var classes = 0
    /** Whether there are several with that of the [value]. */
    fun isAnother(value: Any?): Boolean {
        // in JavaScript any number but a Long is a Double here
        classes = classes or when (value) { null, is String -> 0; is Double -> DOUBLES; is Float -> FLOATS; is Long -> 4; is Int -> 8; is Short -> 16; is Byte -> 32; else -> 0 }
        return isSeveral(classes)
    }
    when (val c = slice?.column) {
        null -> readValues(column).any { isAnother(it) }
        is DoubleColumn -> classes = DOUBLES
        is IntColumn, is LongColumn, is BooleanColumn -> {}
        is DictionaryColumn<*> -> c.dictionary.any { isAnother(it) }
        else -> (0 until slice.size).any { isAnother(slice[it]) }
    }
    return classes
}

/** Whether a column of the class [type] can hold a -0.0. */
internal fun mayHoldDoubles(type: KClass<*>): Boolean = type == Double::class || type == Float::class || isOpenToNumbers(type)

private fun hasSignedZero(slice: ColumnSlice): Boolean = when (val column = slice.column) {
    is DoubleColumn -> hasSignedZero(column.values, slice.addresses)
    is IntColumn, is LongColumn, is BooleanColumn -> false
    is DictionaryColumn<*> -> column.dictionary.any { isSignedZero(it) }
    else -> (0 until slice.size).any { isSignedZero(slice[it]) }
}

/** Whether one of the [values] (those at the [addresses], if any, -1 for none) is a -0.0: told by its bits, or in JavaScript by its sign. */
private fun hasSignedZero(values: DoubleArray, addresses: IntArray?): Boolean {
    val n = addresses?.size ?: values.size
    return overChunks(n, doubleChunks(n)) { _, from, to ->
        var i = from
        if (longsAreObjects) while (i < to && !isSignedZero(if (addresses == null) values[i] else if (addresses[i] < 0) 1.0 else values[addresses[i]])) i++
        else if (addresses == null) while (i < to && values[i].toRawBits() != Long.MIN_VALUE) i++
        else while (i < to && (addresses[i] < 0 || values[addresses[i]].toRawBits() != Long.MIN_VALUE)) i++
        i < to
    }.any { it }
}

private fun isSignedZero(value: Double): Boolean = value == 0.0 && 1.0 / value < 0.0

private fun isSignedZero(value: Any?): Boolean = (value is Double || value is Float) && isSignedZero((value as Number).toDouble())

/** The first of the rows with the same values, equal numbers the same. */
internal fun AnyFrame.distinctRows(): AnyFrame = filterRows { df ->
    val columns = df.columns().toList()
    df.withEqualNumbers(columns).groups(columns).firsts
}.anyFrame()
