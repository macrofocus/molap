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
        "id" to "duckdb", "title" to "DuckDB JDBC", "artifacts" to listOf(
            // A jar per platform, each with its native library (the main jar has no longer that of the Intel Macs)
            "org.duckdb:duckdb_jdbc:2.0.1.0:macos_arm64@macos-aarch64", "org.duckdb:duckdb_jdbc:2.0.1.0:macos_amd64@macos-x86_64",
            "org.duckdb:duckdb_jdbc:2.0.1.0:linux_amd64@linux-x86_64", "org.duckdb:duckdb_jdbc:2.0.1.0:linux_arm64@linux-aarch64",
            "org.duckdb:duckdb_jdbc:2.0.1.0:windows_amd64@windows-x86_64", "org.duckdb:duckdb_jdbc:2.0.1.0:windows_arm64@windows-aarch64",
        ), "transitive" to false,
        "licence" to "MIT", "licenceUrl" to "https://github.com/duckdb/duckdb-java/blob/main/LICENSE", "acceptance" to false,
    ),
)
