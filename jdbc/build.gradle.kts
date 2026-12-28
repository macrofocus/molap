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

    sourceSets {
        val commonMain = getByName("commonMain") {
            dependencies {
                api(project(":molap"))
                implementation("org.macrofocus:kts-core:${project.property("ktsVersion")}")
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
                // The manifests of the drivers downloaded (org.molap.jdbc.JdbcDrivers)
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:${project.property("serializationJsonVersion")}")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
            }
        }
    }
}