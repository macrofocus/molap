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
                // The driver, bundled: BSD-2
                api("org.postgresql:postgresql:${project.property("postgresqlVersion")}")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
            }
        }
    }
}

// PostgreSqlServerTest reads the server given by -Dpostgresql.url=<JDBC URL> (-Dpostgresql.user, -Dpostgresql.password)
tasks.named<Test>("jvmTest") {
    for (name in listOf("postgresql.url", "postgresql.user", "postgresql.password")) {
        System.getProperty(name)?.let { systemProperty(name, it) }
    }
}
