/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */

// MOLAP against Tablesaw from Java, on the common benchmark of every language (benchmark/languages/README.md):
// the million rows of build/dataframe-benchmark/dataset.csv (written by benchmark/run.sh, or by
// python3 benchmark/languages/make_dataset.py), twelve operations, each result materialised and checked against
// MOLAP's. Run with
//
//     ./gradlew :molap-benchmark-java:run
//
// which writes benchmark/results/languages/java-tablesaw.json (DATASET=… to read another file, OUT=… to write
// elsewhere).
plugins {
    java
    application
}
group = "org.molap"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// The repository of MOLAP, whichever build runs this
val molapDir: File = projectDir.resolve("../../..").normalize()

dependencies {
    implementation(project(":molap"))
    implementation(project(":molap-csv"))
    implementation("tech.tablesaw:tablesaw-core:0.44.4")
}

application {
    mainClass.set("org.molap.benchmark.JavaBenchmark")
    applicationDefaultJvmArgs = listOf("-Xmx8g", "-Xms4g")
}

tasks.named<JavaExec>("run") {
    workingDir = molapDir
    systemProperty("molap.version", project.version.toString())
    environment("DATASET", System.getenv("DATASET") ?: molapDir.resolve("build/dataframe-benchmark/dataset.csv").path)
    environment("OUT", System.getenv("OUT") ?: molapDir.resolve("benchmark/results/languages/java-tablesaw.json").path)
}
