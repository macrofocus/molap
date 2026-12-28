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
 * A [JsonContext] with integer based location context.
 */
internal class JsonArrayContext(array: JsonArray) : JsonContext(array) {
    var currentIndex = 0
    fun array(): JsonArray {
        return getValue() as JsonArray
    }

    override fun removeMe() {
        array().remove(currentIndex)
    }

    override fun replaceMe(d: Double) {
        array().set(currentIndex, d)
    }

    override fun replaceMe(d: String) {
        array().set(currentIndex, d)
    }

    override fun replaceMe(d: Boolean) {
        array().set(currentIndex, d)
    }

    override fun replaceMe(value: JsonValue?) {
        array().set(currentIndex, value)
    }
}