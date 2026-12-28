/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.molap.json.tree.JsonValue
import java.nio.file.Path
import java.time.Instant
import java.util.Date

internal actual fun platformElement(value: Any): JsonElement? = when (value) {
    is JsonValue -> value.toJson()?.let { Json.parseToJsonElement(it) } ?: JsonNull
    // In UTC: its text depends on the time zone of the computer
    is Date -> JsonPrimitive(Instant.ofEpochMilli(value.time).toString())
    is Path -> JsonPrimitive(value.toString())
    else -> null
}
