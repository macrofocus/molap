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
                // The driver of the tests, on the class path
                implementation("org.xerial:sqlite-jdbc:${project.property("sqliteJdbcVersion")}")
            }
        }
    }
}

// Downloaded on demand, not bundled: 12 MB, the native libraries of every platform in
// one jar (no jar per platform as for DuckDB). An application can bundle it itself
extra["jdbcDrivers"] = listOf(
    mapOf(
        "id" to "sqlite", "title" to "SQLite JDBC", "artifacts" to listOf("org.xerial:sqlite-jdbc:${project.property("sqliteJdbcVersion")}"),
        // slf4j-api is optional
        "transitive" to false,
        "licence" to "Apache-2.0", "licenceUrl" to "https://github.com/xerial/sqlite-jdbc/blob/master/LICENSE", "acceptance" to false,
    ),
)
