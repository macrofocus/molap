/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.benchmark

// Node.js from Kotlin/JS: the file system, the clock, the environment and the collector

internal actual val platform: String = "Kotlin/JS"

internal actual fun now(): Double = js("performance.now()") as Double

internal actual fun env(name: String): String? = (js("globalThis.process.env[name]") as String?)

internal actual fun readText(path: String): String = js("globalThis.process.getBuiltinModule('fs').readFileSync(path, 'utf8')") as String

internal actual fun writeText(path: String, text: String) {
    js("globalThis.process.getBuiltinModule('fs').writeFileSync(path, text)")
}

internal actual fun exists(path: String): Boolean = js("globalThis.process.getBuiltinModule('fs').existsSync(path)") as Boolean

internal actual fun temporaryFile(name: String): String =
    js("globalThis.process.getBuiltinModule('path').join(globalThis.process.getBuiltinModule('os').tmpdir(), name)") as String

internal actual fun collectGarbage() {
    js("if (globalThis.gc) globalThis.gc()")
}

internal actual fun machine(): String = js("(() => { const os = globalThis.process.getBuiltinModule('os'); return (globalThis.process.env.MOLAP_BENCHMARK_MACHINE || os.cpus()[0].model + ', ' + os.cpus().length + ' cores, macOS ' + globalThis.process.getBuiltinModule('child_process').execFileSync('sw_vers', ['-productVersion']).toString().trim().split('.')[0]) + ', Node.js ' + globalThis.process.versions.node })()") as String

internal actual fun loadAverage(): Double = js("globalThis.process.getBuiltinModule('os').loadavg()[0]") as Double

internal actual fun today(): String = js("new Date().toISOString().slice(0, 10)") as String
