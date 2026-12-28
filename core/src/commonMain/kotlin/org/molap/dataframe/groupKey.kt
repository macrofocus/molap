/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.subset.elementsOf

/** What the [value] is grouped by: an array by its elements, at any depth, as it is equal to itself only; any other by itself. */
internal fun groupKey(value: Any?): Any? = when (value) {
    null, is String, is Number, is Comparable<*> -> value
    is Array<*> -> ArrayElements(value.map { groupKey(it) })
    is ByteArray -> ArrayElements(value.asList())
    else -> elementsOf(value)?.let { ArrayElements(it) } ?: value
}

/** The elements of an array, not equal to a list of the same ones. */
private data class ArrayElements(val elements: List<Any?>)

/**
 * The different values added, in their order: of the arrays of the same elements ([groupKey]), the first one.
 *
 * @author Luc Girardin
 */
internal class DistinctValues {
    val values: MutableSet<Any?> = LinkedHashSet()
    private var arrays: HashSet<Any>? = null

    fun add(value: Any?) {
        val key = groupKey(value)
        if (key === value || (arrays ?: HashSet<Any>().also { arrays = it }).add(key!!)) values.add(value)
    }
}
