/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import org.molap.dataframe.AbstractDataFrame
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass
import org.molap.platform.sharedLazy

/**
 * A data frame on a JSON array of objects, parsed with kotlinx-serialization (available on every target), with the
 * semantics of the JVM and JS `JsonDataFrame`: one row per object, one column per key in the order of first
 * appearance, and the column type derived from the non-null values ([String], [Double], [Boolean], [Array] or
 * [Map]), or [Any] when the values have different types. Numbers are read as [Double], arrays as `Array<Any?>` and
 * objects as `Map<String, Any?>`.
 *
 * @author Luc Girardin
 */
class JsonElementDataFrame(private val array: JsonArray) : AbstractDataFrame<Int, String, Any?>() {
    // read once
    override val isStill: Boolean get() = true

    private val labels: List<String>
    private val classes: List<KClass<*>>

    init {
        val types = LinkedHashMap<String, KClass<*>?>()
        for (element in array) {
            val row = element as? JsonObject ?: continue
            for ((column, value) in row) {
                val type = getClass(value)
                if (column !in types) {
                    types[column] = type
                } else if (type != null) {
                    val currentType = types[column]
                    if (currentType == null) {
                        types[column] = type
                    } else if (currentType != type) {
                        types[column] = Any::class
                    }
                }
            }
        }
        labels = types.keys.toList()
        classes = types.values.map { it ?: Any::class }
    }

    override val rowIndex: UniqueIndex<Int> by sharedLazy { IntegerRangeUniqueIndex(0, array.size - 1) }
    override val columnIndex: UniqueIndex<String> by sharedLazy { DefaultUniqueIndex<String>(labels.toMutableList()) }

    override fun getColumnName(column: String): String? = labels[columnIndex.getAddress(column)]

    override fun getColumnClass(column: String): KClass<*> = classes[columnIndex.getAddress(column)]

    override val rowCount: Int
        get() = array.size

    override val columnCount: Int
        get() = labels.size

    override fun getRowClass(row: Int): KClass<*>? = Any::class

    override fun getValueAt(row: Int, column: String): Any? {
        val jsonObject = array[row] as? JsonObject ?: return null
        return toValue(jsonObject[column])
    }

    companion object {
        private val json = Json { isLenient = true }

        /**
         * Parses [text], either a JSON array of objects or an object whose `data` member is such an array (the
         * layout read by the JVM and JS `JsonDataFrame(String)`).
         */
        fun parse(text: String): JsonElementDataFrame {
            val root = json.parseToJsonElement(text)
            val array = when (root) {
                is JsonArray -> root
                is JsonObject -> root["data"] as? JsonArray
                    ?: throw IllegalArgumentException("JSON object without a \"data\" array")
                else -> throw IllegalArgumentException("Expected a JSON array of objects")
            }
            return JsonElementDataFrame(array)
        }

        private fun getClass(value: JsonElement): KClass<*>? = when (value) {
            is JsonNull -> null
            is JsonPrimitive -> when {
                value.isString -> String::class
                value.booleanOrNull != null -> Boolean::class
                value.doubleOrNull != null -> Double::class
                else -> String::class
            }
            is JsonArray -> Array::class
            is JsonObject -> Map::class
        }

        internal fun toValue(value: JsonElement?): Any? = when (value) {
            null, is JsonNull -> null
            is JsonPrimitive -> when {
                value.isString -> value.content
                else -> value.booleanOrNull ?: value.doubleOrNull ?: value.content
            }
            is JsonArray -> Array(value.size) { toValue(value[it]) }
            is JsonObject -> value.mapValues { toValue(it.value) }
        }
    }
}
