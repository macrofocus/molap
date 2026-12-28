/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.convert

// Kotlin/Native's String.toDouble rounds correctly, as the JVM's
internal actual fun parsePlainDecimal(text: String): Double = text.toDouble()
