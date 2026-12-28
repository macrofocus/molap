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
                // H2, bundled: MPL-2 / EPL-1 (HSQLDB and Derby to come, downloaded)
                api("com.h2database:h2:${project.property("h2Version")}")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
                // Connector/J preferred to MariaDB once downloaded
                implementation(project(":molap-jdbc-mysql"))
                implementation(project(":molap-jdbc-duckdb"))
            }
        }
    }
}

// HSQLDB and Derby, downloaded on demand: the manifest written by jdbcDriverManifest
extra["jdbcDrivers"] = listOf(
    mapOf(
        "id" to "hsqldb", "title" to "HSQLDB", "artifacts" to listOf("org.hsqldb:hsqldb:2.7.4"), "transitive" to false,
        "licence" to "BSD (HSQLDB)", "licenceUrl" to "https://hsqldb.org/web/hsqlLicense.html", "acceptance" to false,
    ),
    mapOf(
        "id" to "derby", "title" to "Apache Derby (embedded)",
        "artifacts" to listOf("org.apache.derby:derbytools:10.17.1.0", "org.apache.derby:derby:10.17.1.0", "org.apache.derby:derbyshared:10.17.1.0"),
        "transitive" to false, "licence" to "Apache-2.0", "licenceUrl" to "https://www.apache.org/licenses/LICENSE-2.0", "acceptance" to false,
    ),
)

// DriverDownloadTest serves the jar of HSQLDB (not on its class path) as a driver to download; -Ddrivers.network=true
// (and -Ddrivers.duckdb=true, 80 MB) downloads the drivers of the manifests from Maven Central
val testDriverJar: Configuration = configurations.create("testDriverJar") { isTransitive = false }
dependencies { testDriverJar("org.hsqldb:hsqldb:2.7.4") }
tasks.named<Test>("jvmTest") {
    inputs.files(testDriverJar)
    doFirst { systemProperty("test.driver.jar", testDriverJar.singleFile.path) }
    for (name in listOf("drivers.network", "drivers.duckdb", "secrets.keychain")) System.getProperty(name)?.let { systemProperty(name, it) }
}
