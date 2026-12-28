/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */

// MOLAP on Kotlin/Wasm against MOLAP on Kotlin/JS, both on Node.js, on the common benchmark of every language
// (benchmark/languages/README.md): the same Kotlin program, through org.molap.api.Frame (the API of the npm package
// and of the C library), compiled to both. Run with
//
//     ./gradlew :molap-benchmark-wasm:bench
//
// which runs the Kotlin/JS build, DuckDB-Wasm (duckdb/bench.mjs, npm install there first), then the Kotlin/Wasm build,
// which checks its values against both and writes benchmark/results/languages/wasm-kotlin-js.json and
// wasm-duckdb.json (DATASET=… to read another file, OUT=… and OUT_DUCKDB=… to write elsewhere).
import org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsExec

plugins {
    kotlin("multiplatform")
}
group = "org.molap"

kotlin {
    js {
        nodejs()
        binaries.executable()
    }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        nodejs()
        binaries.executable()
    }
    sourceSets {
        commonMain {
            dependencies {
                implementation(project(":molap-api"))
            }
        }
    }
}

// The repository of MOLAP, whichever build runs this
val molapDir: File = projectDir.resolve("../../..").normalize()

val dataset = System.getenv("DATASET") ?: molapDir.resolve("build/dataframe-benchmark/dataset.csv").path
val out = System.getenv("OUT") ?: molapDir.resolve("benchmark/results/languages/wasm-kotlin-js.json").path
// the times of the Kotlin/JS run, read by the Kotlin/Wasm run that follows it
val jsTimes = layout.buildDirectory.file("kotlin-js-times.tsv").get().asFile.path
val outDuckdb = System.getenv("OUT_DUCKDB") ?: molapDir.resolve("benchmark/results/languages/wasm-duckdb.json").path
val duckdbTimes = layout.buildDirectory.file("duckdb-wasm-times.tsv").get().asFile.path

// the Node.js of the machine (node on the PATH), as the JavaScript benchmark (npm run bench), not one Gradle downloads
extensions.getByType<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec>().download.set(false)
extensions.getByType<org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec>().download.set(false)

tasks.withType<NodeJsExec>().configureEach {
    nodeArgs += listOf("--max-old-space-size=8192", "--expose-gc")
    environment("DATASET", dataset)
    environment("OUT", out)
    environment("JS_TIMES", jsTimes)
    environment("OUT_DUCKDB", outDuckdb)
    environment("DUCKDB_TIMES", duckdbTimes)
    environment("MOLAP_VERSION", project.version.toString())
}

tasks.register("bench") {
    group = "benchmark"
    description = "Runs the benchmark on Kotlin/JS, then on Kotlin/Wasm, and writes the JSON of the results"
    dependsOn("jsNodeProductionRun", "duckdbRun", "wasmJsNodeProductionRun")
}

// DuckDB-Wasm on the same Node.js (node on the PATH), before Kotlin/Wasm, which reads its times
tasks.register<Exec>("duckdbRun") {
    group = "benchmark"
    description = "Runs the benchmark on DuckDB-Wasm (benchmark/languages/wasm/duckdb)"
    workingDir = file("duckdb")
    commandLine("npm", "run", "--silent", "bench")
    environment("DATASET", dataset)
    environment("DUCKDB_TIMES", duckdbTimes)
    mustRunAfter("jsNodeProductionRun")
}
tasks.named("wasmJsNodeProductionRun") { mustRunAfter("jsNodeProductionRun", "duckdbRun") }
