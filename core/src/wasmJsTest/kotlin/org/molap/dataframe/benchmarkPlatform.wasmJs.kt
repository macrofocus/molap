/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

private fun env(name: String): String? = js("globalThis.process?.env?.[name] ?? null")

private fun now(): Double = js("globalThis.performance.now()")

actual fun benchmarkSetting(name: String): String? = env(name)

actual fun benchmarkNanos(): Long = (now() * 1e6).toLong()
