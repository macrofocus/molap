/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json.tree

/**
 * Parses a JSON text into a tree of [JsonValue]s.
 *
 * @author Luc Girardin
 */
expect object JSON {
    /** The value that the JSON [text] holds. */
    fun <T : JsonValue?> parse(text: String): T
}