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
    // The workbooks read in common code (ExcelWorkbook), without Apache POI, in the browser
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        browser()
        nodejs()
    }

    sourceSets {
        val commonMain = getByName("commonMain") {
            dependencies {
                api(project(":molap"))
            }
        }
        val commonTest = getByName("commonTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
        val jvmMain = getByName("jvmMain") {
            dependencies {
                // Microsoft Excel 97-2004 (.xls) and Excel 2007 and later (.xlsx) workbooks on the JVM
                implementation("org.apache.poi:poi:6.0.1")
                implementation("org.apache.poi:poi-ooxml:6.0.1")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
                implementation(project(":molap-csv"))
            }
        }
    }
}

tasks.withType<Test>().configureEach {
    maxHeapSize = "2g"
    // The tests over a collection of real workbooks, skipped without: -Dmolap.test.workbooks=<folders, separated as in a path>
    System.getProperty("molap.test.workbooks")?.let { systemProperty("molap.test.workbooks", it); outputs.upToDateWhen { false } }
}
