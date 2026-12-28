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
        "id" to "firebird", "title" to "Jaybird (Firebird JDBC)", "artifacts" to listOf("org.firebirdsql.jdbc:jaybird:6.0.7"),
        "licence" to "LGPL-2.1 and BSD-3-Clause", "licenceUrl" to "https://www.firebirdsql.org/en/jdbc-driver/", "acceptance" to false,
    ),
)
