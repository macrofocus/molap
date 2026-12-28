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
actual object JsonFactory {
    actual fun create(string: String): JsonString {
        return string.unsafeCast<JsonString>()
//        return JsonString.create(string)
    }

    actual fun create(number: Double): JsonNumber {
        return number.unsafeCast<JsonNumber>()
//        return JsonNumber.create(number)
    }

    actual fun create(bool: Boolean): JsonBoolean {
        return bool.unsafeCast<JsonBoolean>()
//        return JsonBoolean.create(bool)
    }

    actual fun createArray(): JsonArray {
        val res: dynamic = js("([])")
        return res
//        return string.unsafeCast<JsonString>()
//        return JsonArray.create()
    }

    actual fun createNull(): JsonNull {
        return js("null;")
//        return null as JsonNull
//        return JsonNull.create()
    }

    actual fun createObject(): JsonObject {
        val res: dynamic = js("({})")
        return res
//        return JsonObject.create()
    }

    actual fun <T : JsonValue?> parse(jsonString: String): T {
        return JSON.parse<T>(jsonString)
    }
}