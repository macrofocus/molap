/*
 * Copyright (c) 2020 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    kotlin("multiplatform")
    id("maven-publish")
    // the API reference of the MOLAP site (aggregated by molap-api, configured in the root build.gradle.kts)
    id("org.jetbrains.dokka")
}
group = "org.molap"

kotlin {
    jvm() {
    }
    js {
        useEsModules()
        browser {

        }
    }
    val hostOs = System.getProperty("os.name")
//    val isMingwX64 = hostOs.startsWith("Windows")
//    val nativeTarget = when {
//        hostOs == "Mac OS X" -> macosX64("macos")
//        hostOs == "Linux" -> linuxX64("native")
//        isMingwX64 -> mingwX64("native")
//        else -> throw GradleException("Host OS is not supported in Kotlin/Native.")
//    }

    sourceSets {
        val commonMain = getByName("commonMain") {
            dependencies {
                val coroutinesVersion = project.property("coroutinesVersion") as String
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")

                api(project(":molap"))
                api("org.macrofocus:kts-core:${project.property("ktsVersion")}")
            }
        }
        val commonTest = getByName("commonTest") {
            dependencies {
                implementation(kotlin("test-common"))
                implementation(kotlin("test-annotations-common"))
            }
        }
        val jvmMain = getByName("jvmMain") {
            dependencies {
                api("net.postgis:postgis-jdbc:2025.1.1")
                implementation("org.postgresql:postgresql:42.7.15")

                // The vendor of PostgreSQL in org.molap.jdbc (readPostgreSQL), with molap-jdbc
                api(project(":molap-jdbc-postgresql"))

                implementation("org.jetbrains.exposed:exposed-core:1.6.2")
                api("org.jetbrains.exposed:exposed-jdbc:1.6.2")
                implementation("org.jetbrains.exposed:exposed-kotlin-datetime:1.6.2")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
            }
        }
        val jsMain = getByName("jsMain") {
            dependencies {
            }
        }
        val jsTest = getByName("jsTest") {
            dependencies {
                implementation(kotlin("test-js"))
            }
        }

//        val macosMain = getByName("macosMain")
//        val macosTest = getByName("macosTest")

//        val nativeMain = getByName("nativeMain")
//        val nativeTest = getByName("nativeTest")
    }
}

// WritePostgreSQLTest needs a PostgreSQL with PostGIS, in whose database it makes and drops tables; it is skipped without:
// -Dmolap.postgresql.url=jdbc:postgresql_postGIS://localhost:5432/test?user=postgres
tasks.named<Test>("jvmTest") {
    System.getProperty("molap.postgresql.url")?.let { systemProperty("molap.postgresql.url", it); outputs.upToDateWhen { false } }
}
