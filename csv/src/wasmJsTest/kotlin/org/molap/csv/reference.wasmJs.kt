/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

// JavaScript's parseFloat rounds correctly; Kotlin/Wasm's String.toDouble may be one ulp off
private fun parseFloat(text: String): Double = js("parseFloat(text)")

actual fun correctlyRounded(text: String): Double = parseFloat(text)
