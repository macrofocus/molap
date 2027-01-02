/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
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
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.LongColumn
import org.molap.dataframe.ParallelGroups
import org.molap.dataframe.columnSlice
import org.molap.dataframe.overChunks
import org.molap.dataframe.isInt
import org.molap.dataframe.readValues
import org.molap.datetime.DateTimeTz
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.subset.elementsOf
import org.molap.units.Quantity
import kotlin.reflect.KClass

/*
 * JSON in common code (the JVM, JS, Wasm), after Kotlin DataFrame's readJson and toJson: records, an array of objects.
 */

/**
 * The records of [json] (an array of objects, or an object with such an array as "data") as a column store: a column
 * per field, in the order the fields first appear, the fields of nested objects as columns of their path ("a.b"),
 * arrays as lists; a column of the class of its values (Int, Long, Double for numbers mixed, Boolean, String, Any
 * for anything else), a field missing from a record null there.
 */
fun ColumnStoreDataFrame.Companion.readJson(json: String): ColumnStoreDataFrame<Int, String> {
    val root = Json.parseToJsonElement(json)
    val records = when {
        root is JsonArray -> root
        root is JsonObject && root["data"] is JsonArray -> root["data"] as JsonArray
        else -> throw IllegalArgumentException("Not an array of records, nor an object with one as \"data\"")
    }
    val columns = LinkedHashMap<String, Array<Any?>>()
    records.forEachIndexed { r, record ->
        require(record is JsonObject) { "Record $r is not an object: $record" }
        flatten(record, "") { path, value -> columns.getOrPut(path) { arrayOfNulls(records.size) }[r] = value }
    }
    return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, records.size - 1), columns.map { (name, values) ->
        name to DataColumnBuilder(classOf(values), values.size, lenient = true).addAll(values.asList()).build()
    })
}

private fun flatten(record: JsonObject, prefix: String, put: (String, Any?) -> Unit) {
    for ((key, element) in record) {
        if (element is JsonObject) flatten(element, "$prefix$key.", put) else put(prefix + key, value(element))
    }
}

/** The value of a JSON element: a number of the narrowest class among Int, Long and Double, lists, maps. */
private fun value(element: JsonElement): Any? = when (element) {
    is JsonNull -> null
    is JsonPrimitive -> when {
        element.isString -> element.content
        element.booleanOrNull != null -> element.booleanOrNull
        else -> whole(element) ?: element.doubleOrNull ?: element.content
    }
    is JsonArray -> element.map { value(it) }
    is JsonObject -> element.mapValues { value(it.value) }
}

/** The [element] as an Int or a Long, null if it is not one. */
private fun whole(element: JsonPrimitive): Any? {
    val long = element.longOrNull ?: return null
    // kotlinx.serialization does not see every overflow: 18446744073709551623 was 7
    val text = element.content
    if ((text.length >= 19 || 'e' in text || 'E' in text) && text.toDoubleOrNull() != long.toDouble()) return null
    return element.intOrNull ?: long
}

private fun classOf(values: Array<Any?>): KClass<*> {
    var type: KClass<*>? = null
    for (v in values) {
        if (v == null) continue
        val c: KClass<*> = when (v) {
            is String -> String::class
            // in JavaScript 1.5 is an Int too: by its value there
            is Int -> if (isInt(v)) Int::class else Double::class
            is Long -> Long::class
            is Double -> Double::class
            is Boolean -> Boolean::class
            is List<*> -> List::class
            else -> Any::class
        }
        type = when {
            type == null || type == c -> c
            (type == Int::class && c == Long::class) || (type == Long::class && c == Int::class) -> Long::class
            type in NUMBERS && c in NUMBERS -> Double::class
            else -> return Any::class
        }
    }
    return type ?: String::class
}

private val NUMBERS = setOf(Int::class, Long::class, Double::class)

/**
 * The rows as JSON records, an array of objects: a field per column (its name), numbers as numbers (NaN and the
 * infinities as null), booleans, arrays and lists as arrays, maps as objects, the JSON that a reader left in a cell as
 * it is, a [Quantity] as its amount, a [DateTimeTz] as its ISO 8601 text, bytes as their hexadecimal text, anything else
 * as its text.
 */
fun DataFrame<*, *, *>.toJson(): String {
    @Suppress("UNCHECKED_CAST")
    val frame = this as DataFrame<*, Any?, *>
    val columns = frame.columns().toList()
    val names = columns.map { frame.getColumnName(it) ?: it.toString() }
    if (names.toSet().size != names.size) {
        // a name twice: the last value of it kept, as a JsonObject keeps it
        val values = columns.map { frame.readValues(it) }
        return JsonArray(List(rowCount) { r -> JsonObject(names.indices.associate { c -> names[c] to element(values[c][r]) }) }).toString()
    }
    // written as text rather than made into JsonElements first: the same text (numbers as their toString, as
    // JsonPrimitive writes them; strings and names quoted by JsonPrimitive, a string of a dictionary once), in chunks of
    // rows (in parallel where overChunks is)
    val keys = names.map { JsonPrimitive(it).toString() + ":" }
    val writers = columns.map { cellWriter(frame, it) }
    val n = rowCount
    val chunks = if (ParallelGroups.worth(n)) ParallelGroups.chunks(n) else 1
    val parts = overChunks(n, chunks) { _, from, to ->
        val text = StringBuilder((to - from) * (16 * columns.size + 2))
        for (r in from until to) {
            if (r > 0) text.append(',')
            text.append('{')
            for (c in writers.indices) {
                if (c > 0) text.append(',')
                text.append(keys[c])
                writers[c](text, r)
            }
            text.append('}')
        }
        text
    }
    val json = StringBuilder(parts.sumOf { it.length } + 2).append('[')
    for (part in parts) json.append(part)
    return json.append(']').toString()
}

/** What writes the cell of the [column] in a row, as [element] would make it. */
private fun cellWriter(frame: DataFrame<*, Any?, *>, column: Any?): (StringBuilder, Int) -> Unit {
    val slice = frame.columnSlice(column)
    val c = slice?.column
    return when (c) {
        is DoubleColumn -> { text, r ->
            val a = slice.address(r)
            val v = if (a < 0 || c.isNull(a)) Double.NaN else c.values[a]
            if (v.isNaN() || v.isInfinite()) text.append("null") else text.append(v.toString())
        }
        is IntColumn -> { text, r -> val a = slice.address(r); if (a < 0 || c.isNull(a)) text.append("null") else text.append(c.values[a]) }
        is LongColumn -> { text, r -> val a = slice.address(r); if (a < 0 || c.isNull(a)) text.append("null") else text.append(c.values[a]) }
        is DictionaryColumn<*> -> {
            val quoted = arrayOfNulls<String>(c.dictionary.size)
            val write: (StringBuilder, Int) -> Unit = { text, r ->
                val a = slice.address(r)
                val code = if (a < 0) -1 else c.codes[a]
                if (code < 0) text.append("null")
                else text.append(quoted[code] ?: element(c.dictionary[code]).toString().also { quoted[code] = it })
            }
            write
        }
        else -> {
            val values = frame.readValues(column)
            val write: (StringBuilder, Int) -> Unit = { text, r -> text.append(element(values[r]).toString()) }
            write
        }
    }
}

/** The JSON of the [value] of a cell alone, as [toJson] writes it: for a text with a layout of its own. */
fun cellToJson(value: Any?): String = element(value).toString()

/**
 * A value by its type, as the JSONDataFrameWriter of the JVM writes it, but for the format of the numbers and for a
 * java.util.Date that is itself the value of a cell, which has the date format of its column there.
 */
@OptIn(ExperimentalStdlibApi::class)
private fun element(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is Double -> if (value.isNaN() || value.isInfinite()) JsonNull else JsonPrimitive(value)
    is Float -> if (value.isNaN() || value.isInfinite()) JsonNull else JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is String -> JsonPrimitive(value)
    is Quantity<*> -> element(value.amount)
    is DateTimeTz -> JsonPrimitive(value.toISOString())
    is ByteArray -> JsonPrimitive(value.toHexString())
    // No array has an order: a date is not looked for among them
    else -> (if (value is Comparable<*>) null else elementsOf(value))?.let { elements(it) } ?: platformElement(value) ?: when (value) {
        is Iterable<*> -> elements(value)
        is Map<*, *> -> JsonObject(value.entries.associate { it.key.toString() to element(it.value) })
        else -> JsonPrimitive(value.toString())
    }
}

private fun elements(values: Iterable<*>) = JsonArray(values.map { element(it) })

/**
 * The JSON of a [value] of a type that common code cannot ask for: of the JSON tree of MOLAP (org.molap.json.tree), an
 * external interface in JavaScript, and on the JVM a Date and the path of a file (an Iterable of paths, each of which has
 * itself as its only element). Null for any other value.
 */
internal expect fun platformElement(value: Any): JsonElement?
