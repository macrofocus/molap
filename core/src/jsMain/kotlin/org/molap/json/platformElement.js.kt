/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * An object that JSON.parse made: those of the classes of Kotlin have another prototype. Null, so its text, for an object
 * of a program that has no JSON: one that holds itself, or a BigInt.
 */
internal actual fun platformElement(value: Any): JsonElement? {
    val prototype = js("Object").getPrototypeOf(value)
    if (prototype !== js("Object").prototype) return null
    return try {
        Json.parseToJsonElement(JSON.stringify(value))
    } catch (e: Throwable) {
        null
    }
}
