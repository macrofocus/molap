/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.benchmark

// Node.js from Kotlin/Wasm: the file system, the clock, the environment and the collector (js() only in the body of a
// top-level function, of JavaScript types)

internal actual val platform: String = "Kotlin/Wasm"

internal actual fun now(): Double = performanceNow()

private fun performanceNow(): Double = js("performance.now()")

internal actual fun env(name: String): String? = environment(name)

private fun environment(name: String): String? = js("globalThis.process.env[name] ?? null")

internal actual fun readText(path: String): String = readFile(path)

private fun readFile(path: String): String = js("globalThis.process.getBuiltinModule('fs').readFileSync(path, 'utf8')")

internal actual fun writeText(path: String, text: String) = writeFile(path, text)

private fun writeFile(path: String, text: String): Unit = js("globalThis.process.getBuiltinModule('fs').writeFileSync(path, text)")

internal actual fun exists(path: String): Boolean = existsFile(path)

private fun existsFile(path: String): Boolean = js("globalThis.process.getBuiltinModule('fs').existsSync(path)")

internal actual fun temporaryFile(name: String): String = temporary(name)

private fun temporary(name: String): String =
    js("globalThis.process.getBuiltinModule('path').join(globalThis.process.getBuiltinModule('os').tmpdir(), name)")

internal actual fun collectGarbage() = gc()

private fun gc(): Unit = js("{ if (globalThis.gc) globalThis.gc(); }")

internal actual fun machine(): String = machineOf()

private fun machineOf(): String = js("(() => { const os = globalThis.process.getBuiltinModule('os'); return (globalThis.process.env.MOLAP_BENCHMARK_MACHINE || os.cpus()[0].model + ', ' + os.cpus().length + ' cores, macOS ' + globalThis.process.getBuiltinModule('child_process').execFileSync('sw_vers', ['-productVersion']).toString().trim().split('.')[0]) + ', Node.js ' + globalThis.process.versions.node })()")

internal actual fun loadAverage(): Double = load()

private fun load(): Double = js("globalThis.process.getBuiltinModule('os').loadavg()[0]")

internal actual fun today(): String = date()

private fun date(): String = js("new Date().toISOString().slice(0, 10)")
