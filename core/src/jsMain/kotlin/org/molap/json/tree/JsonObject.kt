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
 * Client-side implementation of JsonObject interface.
 */
// Not @JsNoRuntime on the expect interface: code of the other modules casts to it, which that annotation would forbid
// on JavaScript
@Suppress("JS_ACTUAL_EXTERNAL_INTERFACE_WHILE_EXPECT_WITHOUT_JS_NO_RUNTIME")
actual external interface JsonObject : JsonValue {
}

actual operator fun <T : JsonValue?> JsonObject.get(key: String): T {
//    return js("var value = this[key]; value == null ? value : Object(value);")
    return this.unsafeCast<dynamic>()[key]
}

actual fun JsonObject.getArray(key: String): JsonArray? {
    return get<JsonValue>(key).asJsonArray()
}

actual fun JsonObject.getBoolean(key: String): Boolean {
    return get<JsonValue>(key).asBoolean()
}

actual fun JsonObject.getNumber(key: String): Double {
    return get<JsonValue>(key).asNumber()
}

actual fun JsonObject.getObject(key: String): JsonObject? {
    return get<JsonValue>(key).asJsonObject()
}

actual fun JsonObject.getString(key: String): String? {
    return get<JsonValue>(key).asString()
}

actual fun JsonObject.hasKey(key: String): Boolean {
//    return js("key in this;")
    return this.unsafeCast<dynamic>().hasOwnProperty(key)
}

actual fun JsonObject.keys(): Array<String> {
//    val str: Array<String> = keys0()
//    return reinterpretCast(str)
    return js("Object").keys(this)
}

actual fun JsonObject.put(key: String, value: JsonValue?) {
//    js("this[key] = value;")
    this.unsafeCast<dynamic>()[key] = value
}

actual fun JsonObject.put(key: String, value: String) {
    put(key, JsonFactory.create(value))
}

actual fun JsonObject.put(key: String, value: Double) {
    put(key, JsonFactory.create(value))
}

actual fun JsonObject.put(key: String, bool: Boolean) {
    put(key, JsonFactory.create(bool))
}

/** Gives the [key] the [value]. */
@Deprecated("use {@link #put(String, elemental.json.JsonValue)} instead.")
fun JsonObject.put0(key: String, value: JsonValue?) {
    put(key, value)
}

actual fun JsonObject.remove(key: String?) {
    js("delete this[key];")
}

//    companion object {
//        fun create(): JsonObject {
//            return js("{}")
//        }
//    }
//}