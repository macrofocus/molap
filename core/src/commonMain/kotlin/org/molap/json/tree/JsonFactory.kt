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
 * Factory interface for parsing and creating JSON objects.
 */
expect object JsonFactory {
    /**
     * Create a JsonString from a Java String.
     *
     * @param string a Java String
     * @return the parsed JsonString
     */
    fun create(string: String): JsonString

    /**
     * Create a JsonNumber from a Java double.
     *
     * @param number a Java double
     * @return the parsed JsonNumber
     */
    fun create(number: Double): JsonNumber

    /**
     * Create a JsonBoolean from a Java boolean.
     *
     * @param bool a Java boolean
     * @return the parsed JsonBoolean
     */
    fun create(bool: Boolean): JsonBoolean

    /**
     * Create an empty JsonArray.
     *
     * @return a new JsonArray
     */
    fun createArray(): JsonArray

    /**
     * Create a JsonNull.
     *
     * @return a JsonNull instance
     */
    fun createNull(): JsonNull

    /**
     * Create an empty JsonObject.
     *
     * @return a new JsonObject
     */
    fun createObject(): JsonObject

    /**
     * Parse a String in JSON format and return a JsonValue of the appropriate
     * type.
     *
     * @param jsonString a String in JSON format
     * @return a parsed JsonValue
     */
    @Throws(JsonException::class)
    fun <T : JsonValue?> parse(jsonString: String): T
}