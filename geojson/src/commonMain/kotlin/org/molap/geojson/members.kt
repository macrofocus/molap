/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geojson

import org.molap.json.tree.*

/*
 * The members of a GeoJSON text with their types checked, the same on every platform: in JavaScript the functions of
 * the JSON tree return whatever there is, undefined out of the bounds of an array.
 */

/**
 * The features of a GeoJSON text: those of a collection, a feature alone, or a geometry alone as a feature without
 * properties.
 *
 * @throws IllegalArgumentException if [root] is no GeoJSON, as the error that a service may answer with
 */
internal fun featuresOf(root: JsonValue?): JsonArray {
    if (root == null || root.type !== JsonType.OBJECT) throw IllegalArgumentException("Not GeoJSON: not an object")
    val json = root.asJsonObject()!!
    // Whatever the type of the collection
    val features = json.arrayOrNull("features")
    if (features != null) {
        for (i in 0 until features.length()) features.objectAt(i)
        return features
    }
    val type = json.stringOrNull("type")
        ?: throw IllegalArgumentException("Not GeoJSON: an object without a type, its members ${json.keys().take(10)}")
    // Whatever the case, as the types of the geometries when they are parsed
    val feature = when (type.lowercase()) {
        "feature" -> json
        "point", "linestring", "polygon", "multipoint", "multilinestring", "multipolygon", "geometrycollection" ->
            JsonFactory.createObject().also { it.put("geometry", json) }
        "featurecollection" -> throw IllegalArgumentException("Not GeoJSON: a FeatureCollection without an array of \"features\"")
        else -> throw IllegalArgumentException("Not GeoJSON: an object of type \"$type\"")
    }
    return JsonFactory.createArray().also { it.set(0, feature) }
}

/**
 * The names of the columns of the [properties], then "geometry": a property that is called so too becomes
 * "geometry (2)", rather than take the place of another column.
 */
internal fun columnNames(properties: Set<String>): List<String> = properties.map { property ->
    if (property == "geometry") generateSequence(2) { it + 1 }.map { "geometry ($it)" }.first { it !in properties } else property
} + "geometry"

/** The member [name], null where there is none or it is not of the [type]. */
private fun JsonObject.member(name: String, type: JsonType): JsonValue? {
    val value = if (hasKey(name)) get<JsonValue?>(name) else null
    return if (value != null && value.type === type) value else null
}

internal fun JsonObject.objectOrNull(name: String): JsonObject? = member(name, JsonType.OBJECT)?.asJsonObject()

internal fun JsonObject.arrayOrNull(name: String): JsonArray? = member(name, JsonType.ARRAY)?.asJsonArray()

internal fun JsonObject.stringOrNull(name: String): String? = member(name, JsonType.STRING)?.asString()

/** The coordinates of a geometry. */
internal fun JsonObject.coordinates(): JsonArray = arrayOrNull("coordinates") ?: throw IllegalArgumentException("no coordinates")

/** The element at [index], within the bounds of the array, which must be of the [type]: an exception otherwise. */
private fun JsonArray.element(index: Int, type: JsonType): JsonValue {
    val value = get<JsonValue?>(index)
    if (value == null || value.type !== type) throw IllegalArgumentException("Not GeoJSON: element $index of an array is not of type $type")
    return value
}

internal fun JsonArray.objectAt(index: Int): JsonObject = element(index, JsonType.OBJECT).asJsonObject()!!

// The arrays and the numbers of the coordinates are those of the language in JavaScript, where asking for the type of
// a JSON value takes several times longer than reading it

internal fun JsonArray.arrayAt(index: Int): JsonArray {
    val value = get<JsonValue?>(index)
    return (if (value as Any? is Array<*>) value else element(index, JsonType.ARRAY)).asJsonArray()!!
}

internal fun JsonArray.numberAt(index: Int): Double {
    val value: Any? = get<JsonValue?>(index)
    return if (value is Double) value else element(index, JsonType.NUMBER).asNumber()
}

/** The elevation of a position, its third number: NaN without one, or if it is no number, the position being worth reading. */
internal fun JsonArray.elevation(): Double {
    val value = if (length() > 2) get<JsonValue?>(2) else null
    return if (value != null && (value as Any is Double || value.type === JsonType.NUMBER)) value.asNumber() else Double.NaN
}
