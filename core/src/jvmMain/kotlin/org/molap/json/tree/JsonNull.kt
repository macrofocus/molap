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

import java.io.ObjectStreamException

actual interface JsonNull : JsonValue {

}

/**
 * Server-side implementation of JsonNull.
 */
class JvmJsonNull : JsonNull {
    override fun asNumber(): Double {
        return 0.0
    }

    override fun asBoolean(): Boolean {
        return false
    }

    override fun asString(): String {
        return "null"
    }

    override fun asJsonArray(): JsonArray? {
        return null
    }

    override fun asJsonObject(): JsonObject? {
        return null
    }

    override val `object`: Any
        get() = throw NullPointerException()
    override val type: JsonType
        get() = JsonType.NULL

    override fun jsEquals(value: JsonValue?): Boolean {
        return value == null || value.type === JsonType.NULL
    }

    override fun traverse(visitor: JsonVisitor, ctx: JsonContext) {
        visitor.visitNull(ctx)
    }

    override fun toJson(): String? {
        return null
    }

    override fun toNative(): Any? {
        return null
    }

    @Throws(ObjectStreamException::class)
    private fun readResolve(): Any {
        return NULL_INSTANCE
    }

    companion object {
        private const val serialVersionUID = 1L
        /** The only instance needed. */
        val NULL_INSTANCE: JsonNull = JvmJsonNull()
    }
}