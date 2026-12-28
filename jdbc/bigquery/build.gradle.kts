/*
 * Copyright (c) 2020 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    kotlin("multiplatform")
    id("maven-publish")
}
group = "org.molap"

kotlin {
    jvm() {
    }

    sourceSets {
        val jvmMain = getByName("jvmMain") {
            dependencies {
                api(project(":molap-jdbc"))
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
            }
        }
    }
}

// Downloaded on demand, never bundled: the manifest written by jdbcDriverManifest (root build)
extra["jdbcDrivers"] = listOf(
    mapOf(
        "id" to "bigquery", "title" to "Google BigQuery JDBC", "artifacts" to listOf("com.google.cloud:google-cloud-bigquery-jdbc:1.13.1:all"), "transitive" to false,
        "licence" to "Apache-2.0", "licenceUrl" to "https://www.apache.org/licenses/LICENSE-2.0", "acceptance" to false,
    ),
)
