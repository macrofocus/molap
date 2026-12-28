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
 * A [JsonContext] with String based location index.
 */
internal class JsonObjectContext(value: JsonObject) : JsonContext(value) {
    var currentKey: String? = null
    private fun `object`(): JsonObject {
        return getValue() as JsonObject
    }

    override fun removeMe() {
        `object`().remove(currentKey)
    }

    override fun replaceMe(d: Double) {
        `object`().put(currentKey!!, d)
    }

    override fun replaceMe(d: String) {
        `object`().put(currentKey!!, d)
    }

    override fun replaceMe(d: Boolean) {
        `object`().put(currentKey!!, d)
    }

    override fun replaceMe(value: JsonValue?) {
        `object`().put(currentKey!!, value)
    }
}