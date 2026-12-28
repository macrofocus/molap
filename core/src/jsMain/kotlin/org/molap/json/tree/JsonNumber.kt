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
 * Client-side 'low overhead' JSO implementation using extension method
 * technique.
 */
// Not @JsNoRuntime on the expect interface: code of the other modules casts to it, which that annotation would forbid
// on JavaScript
@Suppress("JS_ACTUAL_EXTERNAL_INTERFACE_WHILE_EXPECT_WITHOUT_JS_NO_RUNTIME")
actual external interface JsonNumber : JsonValue {
    actual val number: Double

}
//class JsonNumber(override val number: Double) : JsonValue(), JsonNumber {
//    private fun valueProd(): Double {
//        return js("this && this.valueOf()")
//    }
//
//    companion object {
//        fun create(number: Double): JsonNumber {
//            return createProd(number)
//        }
//
//        private fun createProd(number: Double): JsonNumber {
//            return JsonNumber(number)
//        }
//    }
//}