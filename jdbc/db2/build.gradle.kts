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
        "id" to "db2", "title" to "IBM Data Server Driver for JDBC (jcc)", "artifacts" to listOf("com.ibm.db2:jcc:12.1.5.0"), "transitive" to false,
        "licence" to "IBM Db2 JDBC driver licence (International Program License Agreement)", "licenceUrl" to "https://www.ibm.com/support/pages/db2-jdbc-driver-versions-and-downloads", "acceptance" to true,
    ),
)
