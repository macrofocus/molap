/*
 * Copyright 2010 Google Inc.
 * Modified by Macrofocus GmbH: ported to Kotlin Multiplatform (from GWT's elemental.json).
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */
package org.molap.json.tree

/**
 * Base interface for all Json values.
 */
expect interface JsonValue {
}

/**
 * Coerces underlying value to boolean according to the rules of Javascript coercion.
 */
expect fun JsonValue.asBoolean(): Boolean

    /**
     * Coerces the underlying value to a number according to the rules of Javascript coercion.
     */
expect fun JsonValue.asNumber(): Double

    /**
     * Coerces the underlying value to a String according to the rules of JavaScript coercion.
     */
expect fun JsonValue.asString(): String?

/** This value as an array, null if it is not one. */
expect fun JsonValue.asJsonArray(): JsonArray?

/** This value as an object, null if it is not one. */
expect fun JsonValue.asJsonObject(): JsonObject?


    /**
     * Returns an enumeration representing the fundamental JSON type.
     */
expect val JsonValue.type: JsonType

    /**
     * Returns a serialized JSON string representing this value.
     * @return
     */
expect fun JsonValue.toJson(): String?

    /**
     * Equivalent of Javascript '==' operator comparison between two values.
     */
expect fun JsonValue.jsEquals(value: JsonValue?): Boolean

    /**
     * If used in a GWT context (dev or prod mode), converts the object to a native JavaScriptObject
     * suitable for passing to JSNI methods. Otherwise, returns the current object in other contexts,
     * such as server-side use.
     */
expect fun JsonValue.toNative(): Any?
