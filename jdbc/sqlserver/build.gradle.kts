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
                // The driver, bundled: MIT
                api("com.microsoft.sqlserver:mssql-jdbc:${project.property("mssqlJdbcVersion")}")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
            }
        }
    }
}

// jTDS for Sybase ASE (LGPL, unmaintained since 2013 but the only open driver), downloaded on demand
extra["jdbcDrivers"] = listOf(
    mapOf(
        "id" to "jtds", "title" to "jTDS", "artifacts" to listOf("net.sourceforge.jtds:jtds:1.3.1"), "transitive" to false,
        "licence" to "LGPL-2.1", "licenceUrl" to "https://jtds.sourceforge.net/license.html", "acceptance" to false,
    ),
)
