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
description = "Shapefiles (.shp, .dbf, .cpg and the coordinate system of the .prj) read as MOLAP data frames of KTS geometries"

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
    // iOS and iPadOS, with iosEnabled=true, as molap
    if ((project.findProperty("iosEnabled") as String?).toBoolean()) {
        iosArm64()
        iosSimulatorArm64()
    }

    sourceSets {
        val commonMain = getByName("commonMain") {
            dependencies {
                // api: ShapefileDataFrame is a MOLAP data frame of KTS geometries
                api(project(":molap"))
                api("org.macrofocus:kts-core:${project.property("ktsVersion")}")
            }
        }
        val commonTest = getByName("commonTest") {
            dependencies {
                implementation(kotlin("test-common"))
                implementation(kotlin("test-annotations-common"))
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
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
    }
}
