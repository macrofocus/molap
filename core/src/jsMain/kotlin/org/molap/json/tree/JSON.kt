/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json.tree

actual object JSON {
    actual fun <T : JsonValue?> parse(text: String): T {
        return kotlin.js.JSON.parse<T>(text)
    }
}