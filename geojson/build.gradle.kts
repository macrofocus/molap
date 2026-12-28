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

    val hostOs = System.getProperty("os.name")
//    val isMingwX64 = hostOs.startsWith("Windows")
//    val nativeTarget = when {
//        hostOs == "Mac OS X" -> macosX64("macos")
//        hostOs == "Linux" -> linuxX64("native")
//        isMingwX64 -> mingwX64("native")
//        else -> throw GradleException("Host OS is not supported in Kotlin/Native.")
//    }

    // The GeoJSONDataFrame implementation on MOLAP's JSON tree (org.molap.json.tree), shared by the JVM, wasmJs and iOS targets
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
    applyDefaultHierarchyTemplate {
        common {
            group("jvmAndWasm") {
                withJvm()
                withWasmJs()
                withIos()
            }
        }
    }

    sourceSets {
        val commonMain = getByName("commonMain") {
            dependencies {
                // api: GeoJSONDataFrame is a MOLAP data frame of KTS geometries, and
                // getJsonGeometry returns a JSON object of MOLAP's JSON tree
                api(project(":molap"))
                api("org.macrofocus:kts-core:${project.property("ktsVersion")}")

                // api: Source and Sink (readGeoJson, writeGeoJson)
                api("org.jetbrains.kotlinx:kotlinx-io-core:0.9.3")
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
//                implementation("org.apache.arrow:arrow-vector:3.0.0")
//                implementation("org.apache.arrow:arrow-memory-netty:3.0.0")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
                // GeoComparisonBenchmark reads Shapefiles too
                implementation(project(":molap-shapefile"))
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
        val wasmJsTest = getByName("wasmJsTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }

//        val macosMain = getByName("macosMain")
//        val macosTest = getByName("macosTest")

//        val nativeMain = getByName("nativeMain")
//        val nativeTest = getByName("nativeTest")
    }
}
// The comparison with GeoPandas (GeoComparisonBenchmark) reads the files of GEO_BENCHMARK_DIR, made by benchmark
tasks.withType<Test> {
    System.getenv("GEO_BENCHMARK_DIR")?.let {
        environment("GEO_BENCHMARK_DIR", it)
        for (name in listOf("GEO_BENCHMARK_WARMUP", "GEO_BENCHMARK_RUNS", "GEO_BENCHMARK_ONLY")) System.getenv(name)?.let { v -> environment(name, v) }
        // a recording of the benchmark (Java Flight Recorder) into the file GEO_BENCHMARK_JFR, to see where it spends its time
        System.getenv("GEO_BENCHMARK_JFR")?.let { file -> jvmArgs("-XX:StartFlightRecording=filename=$file,settings=profile") }
        // the processors the JVM sees (GEO_BENCHMARK_PROCESSORS): 1 to time the operations on one thread, as in a browser
        System.getenv("GEO_BENCHMARK_PROCESSORS")?.let { n -> jvmArgs("-XX:ActiveProcessorCount=$n") }
        maxHeapSize = "4g"
        testLogging { showStandardStreams = true }
    }
}
