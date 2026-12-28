/*
 * Copyright (c) 2020 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    kotlin("multiplatform")
    id("maven-publish")
    // the API reference of the MOLAP site (aggregated by molap-api, configured in the root build.gradle.kts)
    id("org.jetbrains.dokka")
}
group = "org.molap"

kotlin {
    jvm() {
    }
    js {
        useEsModules()
        browser {

        }
    }
    // No code for the browser: the target is there so that common code compiled for it can depend on this module
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        browser()
    }
    val hostOs = System.getProperty("os.name")
//    val isMingwX64 = hostOs.startsWith("Windows")
//    val nativeTarget = when {
//        hostOs == "Mac OS X" -> macosX64("macos")
//        hostOs == "Linux" -> linuxX64("native")
//        isMingwX64 -> mingwX64("native")
//        else -> throw GradleException("Host OS is not supported in Kotlin/Native.")
//    }

    sourceSets {
        val commonMain = getByName("commonMain") {
            dependencies {
                api(project(":molap"))
            }
        }
        val commonTest = getByName("commonTest") {
            dependencies {
                implementation(kotlin("test-common"))
                implementation(kotlin("test-annotations-common"))
            }
        }
        val jvmMain = getByName("jvmMain") {
            dependencies {
                api("org.apache.arrow:arrow-vector:20.0.0")
                implementation("org.apache.arrow:arrow-memory-netty:20.0.0")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
                implementation("org.apache.arrow:arrow-memory-unsafe:20.0.0")
            }
        }
        val jsMain = getByName("jsMain") {
            dependencies {
            }
        }
        val jsTest = getByName("jsTest") {
            dependencies {
                implementation(kotlin("test-js"))
            }
        }

//        val macosMain = getByName("macosMain")
//        val macosTest = getByName("macosTest")

//        val nativeMain = getByName("nativeMain")
//        val nativeTest = getByName("nativeTest")
    }
}

tasks.named<Test>("jvmTest") {
    // The allocator of Arrow on Unsafe: that on Netty fails on JDK 25 (EmptyByteBuf.memoryAddress) (ReadArrowTest)
    jvmArgs = listOf("--add-opens", "java.base/java.nio=ALL-UNNAMED", "-Darrow.allocation.manager.type=Unsafe")
}
