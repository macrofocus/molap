/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */

// The time-series benchmark of MOLAP (benchmark/timeseries/README.md): its questions on
// MOLAP's column store, on the JVM, the times appended to a time.csv in db-benchmark's format. Built by
//
//     ./gradlew :molap-benchmark-timeseries:installDist
//
// and run by benchmark/timeseries/run.sh (not through Gradle, so that no Gradle process runs beside it).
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
    implementation(project(":molap-csv"))
}

application {
    mainClass.set("org.molap.benchmark.timeseries.TimeSeriesBenchmarkKt")
    applicationName = "molap-timeseries-benchmark"
}

tasks.named<Jar>("jar") {
    manifest { attributes("Implementation-Version" to project.version.toString()) }
}
