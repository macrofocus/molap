/*
 * Copyright (c) 2020 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    kotlin("multiplatform")
    id("maven-publish")
    // the API reference of the MOLAP site (aggregated by molap-api: ./gradlew :molap-api:dokkaGenerate)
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
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        browser()
        nodejs()
    }
    // iOS and iPadOS, with iosEnabled=true: the device and the simulator of Apple silicon
    if ((project.findProperty("iosEnabled") as String?).toBoolean()) {
        iosArm64()
        iosSimulatorArm64()
    }
    // The C library of MOLAP, with nativeEnabled=true
    if ((project.findProperty("nativeEnabled") as String?).toBoolean()) {
        macosArm64()
        // the other platforms of the R package (bindings/r/tools/libmolap.sh)
        linuxX64()
        linuxArm64()
        mingwX64()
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
                implementation("org.macrofocus:kts-core:${project.property("ktsVersion")}")

                api("org.jetbrains.kotlinx:kotlinx-io-core:0.9.3")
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
                // kotlin-reflect is a JVM library: not available to the js/wasmJs targets
                implementation("org.jetbrains.kotlin:kotlin-reflect:2.5.0")
//                implementation("org.apache.arrow:arrow-vector:3.0.0")
//                implementation("org.apache.arrow:arrow-memory-netty:3.0.0")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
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
        val wasmJsTest = getByName("wasmJsTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }

//        val macosMain = getByName("macosMain")
//        val macosTest = getByName("macosTest")

//        val nativeMain = getByName("nativeMain")
//        val nativeTest = getByName("nativeTest")
    }
}