/*
 * Copyright (c) 2020 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    kotlin("multiplatform")
    id("maven-publish")
    // the API reference of the MOLAP site (aggregated by molap-api: ./gradlew :molap-api:dokkaGenerate)
    id("org.jetbrains.dokka")
    kotlin("plugin.serialization") version "2.5.0"
}
group = "org.molap"
// The description of the POM of its publications
description = "MOLAP, the data frame library of Kotlin Multiplatform: a column store whose views follow their source, with " +
    "filters, sorts, group-bys, joins and an expression language, on the JVM, in the browser and natively"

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
}

// The licence, and the notices of the software its code is ported from, or follows, in the jar, the klibs and the metadata jar
tasks.withType<org.gradle.jvm.tasks.Jar>().matching { it.name in setOf("jvmJar", "jsJar", "wasmJsJar", "allMetadataJar") }.configureEach {
    metaInf { from(layout.projectDirectory.files("../LICENSE", "../NOTICE", "../THIRD-PARTY-NOTICES.txt")) }
}

kotlin {
    jvm() {
    }
    js {
//        attributes.attribute(frameworkAttribute, "js")
        browser {
        }
    }
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    wasmJs {
        browser()
        nodejs {
            // The benchmarks, which run only when given (no timeout to raise: the Wasm tests on Node.js do not run
            // with Mocha)
            testTask {
                System.getenv("MOLAP_BENCHMARK")?.let { environment("MOLAP_BENCHMARK", it) }
            }
        }
    }
    // iOS and iPadOS, with iosEnabled=true: the device and the simulator of Apple silicon
    if ((project.findProperty("iosEnabled") as String?).toBoolean()) {
        iosArm64()
        iosSimulatorArm64()
    }
    // The C library of MOLAP for the languages outside Kotlin, with nativeEnabled=true
    if ((project.findProperty("nativeEnabled") as String?).toBoolean()) {
        macosArm64()
        // the other platforms of the R package (bindings/r/tools/libmolap.sh)
        linuxX64()
        linuxArm64()
        mingwX64()
    }
    val hostOs = System.getProperty("os.name")
//    val isMingwX64 = hostOs.startsWith("Windows")
//    val nativeTarget = when {
//        hostOs == "Mac OS X" -> macosX64("native")
//        hostOs == "Linux" -> linuxX64("native")
//        isMingwX64 -> mingwX64("native")
//        else -> throw GradleException("Host OS is not supported in Kotlin/Native.")
//    }

    sourceSets {
        val commonMain = getByName("commonMain") {
            // api: the types of these libraries are in the public signatures of MOLAP, which its users compile against
            // (and the published metadata then lists them for compilation, not only at run time)
            dependencies {
                val coroutinesVersion = project.property("coroutinesVersion") as String
                // CoroutineScope (ParquetDataFrame), Job (loadInBackground), Flow (datetimeFlow, hourlyFlow)
                api("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")

                // kts-core: the geometries and envelopes (clip, reproject, union, GridIndex, IsoWkb)
                api("org.macrofocus:kts-core:${project.property("ktsVersion")}")
                // JsonObject (CoordinateSystem.ofProjJson), JsonArray (JsonElementDataFrame)
                api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

                // Source and Sink (readParquet, writeCsv, writeJson)
                api("org.jetbrains.kotlinx:kotlinx-io-core:0.9.3")

                // LocalDate, LocalDateTime, DayOfWeek (BusinessCalendar, the date formats, resample, offsets)
                api("org.jetbrains.kotlinx:kotlinx-datetime:0.9.1")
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
                // kotlin-reflect is a JVM library: not available to the js/wasmJs targets
                implementation("org.jetbrains.kotlin:kotlin-reflect:2.5.0")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
                // the reference of the port of its geodesics and polygon areas (org.molap.geometry.Geodesic, PolygonArea)
                implementation("net.sf.geographiclib:GeographicLib-Java:2.2")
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
// The benchmarks of the document format hold the largest documents of the corpus several times over
tasks.withType<Test>().configureEach {
    maxHeapSize = "4g"
    // Tests over larger data than the repository has, skipped without: -Dmolap.test.documents=<a folder of zip and gzip
    // files>, -Dmolap.test.cshapes=<the GeoParquet file of CShapes 2.0>
    for (name in listOf("molap.test.documents", "molap.test.cshapes")) {
        System.getProperty(name)?.let { systemProperty(name, it); outputs.upToDateWhen { false } }
    }
    // the rows of ColumnStoreBenchmark, which runs only when given
    System.getenv("MOLAP_BENCHMARK")?.let { environment("MOLAP_BENCHMARK", it) }
    // A recording of a benchmark (Java Flight Recorder) into the file MOLAP_BENCHMARK_JFR, to see where it spends its time
    System.getenv("MOLAP_BENCHMARK_JFR")?.let { jvmArgs("-XX:StartFlightRecording=filename=$it,settings=profile") }
}
