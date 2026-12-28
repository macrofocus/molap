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
        "id" to "oracle", "title" to "Oracle JDBC (ojdbc11)", "artifacts" to listOf("com.oracle.database.jdbc:ojdbc11:23.26.4.0.0"), "transitive" to false,
        "licence" to "Oracle Free Use Terms and Conditions", "licenceUrl" to "https://www.oracle.com/downloads/licenses/oracle-free-license.html", "acceptance" to true,
    ),
)
