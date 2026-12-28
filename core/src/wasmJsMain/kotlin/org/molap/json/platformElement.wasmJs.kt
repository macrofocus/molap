/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import org.molap.json.tree.JsonValue

internal actual fun platformElement(value: Any): JsonElement? =
    if (value is JsonValue) value.toJson()?.let { Json.parseToJsonElement(it) } ?: JsonNull else null
