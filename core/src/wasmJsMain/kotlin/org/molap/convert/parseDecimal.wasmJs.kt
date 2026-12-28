/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.convert

private fun parseFloat(text: String): Double = js("parseFloat(text)")

// JavaScript's parseFloat rounds correctly; Kotlin/Wasm's String.toDouble may be one ulp off (-10595.12118192622349)
internal actual fun parsePlainDecimal(text: String): Double = parseFloat(text)
