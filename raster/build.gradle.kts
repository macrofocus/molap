/*
 * Copyright (c) 2020 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */

// molap-raster: N-dimensional arrays (Zarr, GeoTIFF, NetCDF on the JVM) as data frames and as rasters over a map, and the
// operations between rasters and the rows of a data frame. Common code, as molap.
plugins {
    kotlin("multiplatform")
    id("maven-publish")
    // the API reference of the MOLAP site (aggregated by molap-api, configured in the root build.gradle.kts)
    id("org.jetbrains.dokka")
}
group = "org.molap"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvm {
        compilerOptions {
            jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
        }
    }
    js {
        browser {
        }
    }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        browser()
        nodejs()
    }
    // iOS and iPadOS, with iosEnabled=true, as molap
    if ((project.findProperty("iosEnabled") as String?).toBoolean()) {
        iosArm64()
        iosSimulatorArm64()
    }

    sourceSets {
        val commonMain = getByName("commonMain") {
            dependencies {
                val coroutinesVersion = project.property("coroutinesVersion") as String
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")

                api(project(":molap"))
                // api: the polygons of the statistics within them (zonal, coverage, rasterize take KTS geometries)
                api("org.macrofocus:kts-core:${project.property("ktsVersion")}")
                // api: the attributes of the Zarr arrays (ZarrArray.fillValue, the codecs) are JSON elements
                api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
            }
        }
        val commonTest = getByName("commonTest") {
            dependencies {
                implementation(kotlin("test-common"))
                implementation(kotlin("test-annotations-common"))

                val coroutinesVersion = project.property("coroutinesVersion") as String
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:$coroutinesVersion")
            }
        }
        val jvmMain = getByName("jvmMain") {
            dependencies {
                // NetCDF 3 and NetCDF 4 / HDF5 on the desktop (NetcdfDataset); the browser has none. api: NetcdfDataset
                // and NetcdfVariable show their NetcdfFile, Group and Variable
                api("edu.ucar:cdm-core:5.11.1")
                // Its API returns Guava's lists, which come with it at run time
                compileOnly("com.google.guava:guava:33.8.0-jre")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
            }
        }
        val jsTest = getByName("jsTest") {
            dependencies {
                implementation(kotlin("test-js"))
            }
        }
        val wasmJsTest = getByName("wasmJsTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}
