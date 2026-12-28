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
                // The driver of MariaDB, bundled (LGPL, unmodified), which reads MySQL too; MySQL Connector/J (GPL) is never bundled
                api("org.mariadb.jdbc:mariadb-java-client:${project.property("mariadbVersion")}")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
            }
        }
    }
}

// MySQL Connector/J (GPL with the Universal FOSS Exception), never bundled: downloaded when the user asks for it,
// otherwise the bundled driver of MariaDB reads MySQL
extra["jdbcDrivers"] = listOf(
    mapOf(
        "id" to "mysql-connector-j", "title" to "MySQL Connector/J", "artifacts" to listOf("com.mysql:mysql-connector-j:26.10.0"),
        "licence" to "GPLv2 with the Universal FOSS Exception", "licenceUrl" to "https://github.com/mysql/mysql-connector-j/blob/release/9.x/LICENSE",
        "acceptance" to true,
    ),
)
