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
 * Represents a Json object.
 */
expect interface JsonObject : JsonValue {
}

/**
 * Return the element (uncoerced) as a JsonValue.
 */
expect operator fun <T : JsonValue?> JsonObject.get(key: String): T

/**
 * Return the element (uncoerced) as a JsonArray. If the type is not an array,
 * this can result in runtime errors.
 */
expect fun JsonObject.getArray(key: String): JsonArray?

/**
 * Return the element (uncoerced) as a boolean. If the type is not a boolean,
 * this can result in runtime errors.
 */
expect fun JsonObject.getBoolean(key: String): Boolean

/**
 * Return the element (uncoerced) as a number. If the type is not a number, this
 * can result in runtime errors.
 */
expect fun JsonObject.getNumber(key: String): Double

/**
 * Return the element (uncoerced) as a JsonObject If the type is not an object,,
 * this can result in runtime errors.
 */
expect fun JsonObject.getObject(key: String): JsonObject?

/**
 * Return the element (uncoerced) as a String. If the type is not a String, this
 * can result in runtime errors.
 */
expect fun JsonObject.getString(key: String): String?

/**
 * All keys of the object.
 */
expect fun JsonObject.keys(): Array<String>

/**
 * Set a given key to the given value.
 */
expect fun JsonObject.put(key: String, value: JsonValue?)

/**
 * Set a given key to the given String value.
 */
expect fun JsonObject.put(key: String, value: String)

/**
 * Set a given key to the given double value.
 */
expect fun JsonObject.put(key: String, value: Double)

/**
 * Set a given key to the given boolean value.
 */
expect fun JsonObject.put(key: String, bool: Boolean)

/**
 * Test whether a given key has present.
 */
expect fun JsonObject.hasKey(key: String): Boolean

/**
 * Remove a given key and associated value from the object.
 * @param key
 */
expect fun JsonObject.remove(key: String?)
