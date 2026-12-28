/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */

// The raster benchmark of MOLAP (benchmark/raster/README.md): its questions on molap-raster, on the JVM, the
// times appended to a time.csv in db-benchmark's format. Built by
//
//     ./gradlew :molap-benchmark-raster:installDist
//
// and run by benchmark/raster/run.sh (not through Gradle, so that no Gradle process runs beside it).
plugins {
    kotlin("jvm")
    application
}
group = "org.molap"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":molap"))
    implementation(project(":molap-raster"))
    val coroutinesVersion = project.property("coroutinesVersion") as String
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")
}

application {
    mainClass.set("org.molap.benchmark.raster.RasterBenchmarkKt")
    applicationName = "molap-raster-benchmark"
}

tasks.named<Jar>("jar") {
    manifest { attributes("Implementation-Version" to project.version.toString()) }
}
