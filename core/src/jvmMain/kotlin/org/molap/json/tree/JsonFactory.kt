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
 * Implementation of JsonFactory interface using org.json library.
 */
actual object JsonFactory {
    actual fun create(string: String): JsonString {
        return JvmJsonString(string)
    }

    actual fun create(number: Double): JsonNumber {
        return JvmJsonNumber(number)
    }

    actual fun create(bool: Boolean): JsonBoolean {
        return JvmJsonBoolean(bool)
    }

    actual fun createArray(): JsonArray {
        return JvmJsonArray(this)
    }

    actual fun createNull(): JsonNull {
        return JvmJsonNull.NULL_INSTANCE
    }

    actual fun createObject(): JsonObject {
        return JvmJsonObject(this)
    }

    @Throws(JsonException::class)
    actual fun <T : JsonValue?> parse(jsonString: String): T {
        var jsonString = jsonString
        if (jsonString.startsWith("(") && jsonString.endsWith(")")) {
            // some clients send in (json) expecting an eval is required
            jsonString = jsonString.substring(1, jsonString.length - 1)
        }
        return JsonTokenizer(this, jsonString).nextValue()
    }
}