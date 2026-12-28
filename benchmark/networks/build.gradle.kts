/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */

// The networks benchmark of MOLAP (benchmark/networks/README.md): one Kotlin program on the JVM, on Node.js as Kotlin/JS and as
// Kotlin/Wasm, and native. Built and run by benchmark/networks/run.sh
plugins {
    kotlin("multiplatform")
}
group = "org.molap"

kotlin {
    jvm {
        @OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
        binaries {
            executable {
                mainClass.set("org.molap.benchmark.networks.NetworksBenchmarkKt")
                applicationName = "molap-networks-benchmark"
            }
        }
    }
    js {
        nodejs()
        binaries.executable()
    }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        nodejs()
        binaries.executable()
    }
    if ((project.findProperty("nativeEnabled") as String?).toBoolean()) {
        macosArm64 {
            binaries.executable {
                entryPoint = "org.molap.benchmark.networks.main"
            }
        }
    }
    sourceSets {
        commonMain {
            dependencies {
                implementation(project(":molap"))
            }
        }
    }
}

// the Node.js of the machine (node on the PATH), as the other benchmarks, not one Gradle downloads
extensions.getByType<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsEnvSpec>().download.set(false)
extensions.getByType<org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec>().download.set(false)

tasks.withType<org.jetbrains.kotlin.gradle.targets.js.nodejs.NodeJsExec>().configureEach {
    nodeArgs += "--max-old-space-size=8192"
}
