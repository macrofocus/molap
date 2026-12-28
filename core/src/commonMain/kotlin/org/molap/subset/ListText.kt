/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.molap.json.platformElement

/** The most elements of a value that has a place: with more it is a vector or a time series, another one in every row. */
internal const val ELEMENTS_PLACED = 30

/** The elements of an array written at most, in a text that is no place. */
private const val ELEMENTS_WRITTEN = 100

/**
 * The place of a list, a map, an array or a JSON object among the values of a column ([RangeOrder.placeOf]): the text that
 * shows it. An array is written by its elements ("a, b"), which its own text does not say; two
 * of the same text have the same place. Not Comparable, so that it comes after the texts, as such a value does in a sort.
 *
 * @author Luc Girardin
 */
internal class ListText private constructor(val value: Any, private val text: String) {
    override fun equals(other: Any?): Boolean = other is ListText && text == other.text
    override fun hashCode(): Int = text.hashCode()
    override fun toString(): String = text

    companion object {
        /** That of the [value], null if it is none of these (bytes), or has too many elements. */
        fun of(value: Any): ListText? {
            if (value is Collection<*> || value is Map<*, *> || elementsOf(value) != null) return if (leftAfter(value, ELEMENTS_PLACED) < 0) null else ListText(value, text(value))
            // Of the JSON tree of MOLAP
            val json = platformElement(value)?.takeIf { it !is JsonPrimitive } ?: return null
            return if (leftAfter(json, ELEMENTS_PLACED) < 0) null else ListText(value, json.toString())
        }

        /** How many more elements there may be after those of the [value], at any depth, of the [left]; below 0 if it has more. */
        private fun leftAfter(value: Any?, left: Int): Int {
            val elements = when (value) {
                null, is String, is Number -> return left
                is Map<*, *> -> value.values
                is Collection<*> -> value
                else -> elementsOf(value) ?: return tree(value)?.let { leftAfter(it, left) } ?: left
            }
            var rest = left - elements.size
            if (rest < 0) return rest
            for (element in elements) {
                rest = leftAfter(element, rest)
                if (rest < 0) return rest
            }
            return rest
        }

        /** The object or the array that the [value] is in the JSON tree of MOLAP, or an object of JavaScript; null for any other. */
        private fun tree(value: Any): JsonElement? = json(value)?.takeIf { it !is JsonPrimitive }

        private fun json(value: Any): JsonElement? = if (value is Comparable<*> || value is JsonElement) null else platformElement(value)

        /** The text of a [value], of any size: that of a long array is cut. */
        fun text(value: Any): String {
            val elements = elementsOf(value)
            return when {
                value is ListText || value is Comparable<*> || value is JsonElement -> value.toString()
                elements != null -> elements.asSequence().filterNotNull().joinToString(limit = ELEMENTS_WRITTEN, truncated = "\u2026") { held(it) }
                value is ByteArray -> ""
                value is Map<*, *> && holdsArray(value) -> value.entries.joinToString(prefix = "{", postfix = "}") { "${it.key}=${held(it.value)}" }
                value is Collection<*> && holdsArray(value) -> value.joinToString(prefix = "[", postfix = "]") { held(it) }
                value is Map<*, *> || value is Collection<*> -> value.toString()
                // A text without its quotes
                else -> json(value)?.let { if (it is JsonPrimitive) it.content else it.toString() } ?: value.toString()
            }
        }

        private fun held(element: Any?): String = when {
            element == null -> "null"
            elementsOf(element) != null -> "[${text(element)}]"
            else -> text(element)
        }

        /** Whether it holds an array, or a value of the JSON tree, whose own text is its class and address too. */
        fun holdsArray(value: Any?): Boolean = when (value) {
            null, is Comparable<*>, is JsonElement -> false
            is Map<*, *> -> value.values.any { holdsArray(it) }
            is ByteArray -> true
            else -> elementsOf(value) != null || (if (value is Collection<*>) value.any { holdsArray(it) } else json(value) != null)
        }
    }
}

/** The elements of an array of any type but bytes, not copied; null for any other value. */
@OptIn(ExperimentalUnsignedTypes::class)
internal fun elementsOf(value: Any?): List<Any?>? = when (value) {
    is Array<*> -> value.asList()
    is BooleanArray -> value.asList()
    is CharArray -> value.asList()
    is ShortArray -> value.asList()
    is IntArray -> value.asList()
    is LongArray -> value.asList()
    is FloatArray -> value.asList()
    is DoubleArray -> value.asList()
    // Collections, whose own text is that of their class
    is UByteArray -> value.asList()
    is UShortArray -> value.asList()
    is UIntArray -> value.asList()
    is ULongArray -> value.asList()
    else -> null
}
