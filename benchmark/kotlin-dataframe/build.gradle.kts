/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */

// MOLAP against Kotlin DataFrame (org.jetbrains.kotlinx:dataframe) on the JVM, over the same rows: DataFrameComparisonBenchmark,
// which benchmark/run.sh runs (it writes dataset.csv for pandas and Polars), MemoryBenchmark, the memory their
// frames take, and HotspotBenchmark, MOLAP alone on the operations it was slower on. They are tests, run only when asked for:
//
//     ./gradlew :molap-benchmark-kotlin-dataframe:test --tests '*DataFrameComparisonBenchmark*' --rerun
//     MEMORY_BENCHMARK=1 ./gradlew :molap-benchmark-kotlin-dataframe:test --tests '*MemoryBenchmark*' --rerun
//     HOTSPOT_BENCHMARK=1 ./gradlew :molap-benchmark-kotlin-dataframe:test --tests '*HotspotBenchmark*' --rerun
//
plugins {
    kotlin("jvm")
}
group = "org.molap"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    testImplementation(project(":molap"))
    testImplementation(project(":molap-csv"))
    // kotlin_json.py reads this version for the results (the version DataFrameComparisonBenchmark runs)
    testImplementation("org.jetbrains.kotlinx:dataframe:1.0.0")
    testImplementation(kotlin("test-junit"))
}

// Kotlin DataFrame 1.0.0 loads kotlinx.datetime.Instant, which kotlinx-datetime deletes since 0.9.0 (NoClassDefFoundError
// in toDataFrame): the build of the same version that keeps it, which is binary compatible with the one MOLAP is compiled with
configurations.matching { it.name == "testRuntimeClasspath" }.configureEach {
    resolutionStrategy.eachDependency {
        if (requested.group == "org.jetbrains.kotlinx" && requested.name.startsWith("kotlinx-datetime") && !requested.version.orEmpty().endsWith("-compat")) {
            useVersion("${requested.version}-0.6.x-compat")
        }
    }
}

// The comparison with Kotlin DataFrame holds a million rows in both libraries at once
tasks.withType<Test> {
    maxHeapSize = "8g"
    System.getenv("DATAFRAME_BENCHMARK_ROWS")?.let { environment("DATAFRAME_BENCHMARK_ROWS", it) }
    // A recording of the benchmark (Java Flight Recorder) into the file DATAFRAME_BENCHMARK_JFR, to see where it spends its time
    System.getenv("DATAFRAME_BENCHMARK_JFR")?.let { jvmArgs("-XX:StartFlightRecording=filename=$it,settings=profile") }
    // The directory the rows and the results are written to, for the comparison with pandas (benchmark)
    System.getenv("DATAFRAME_BENCHMARK_OUT")?.let { environment("DATAFRAME_BENCHMARK_OUT", it) }
    System.getenv("DATAFRAME_BENCHMARK_ONLY")?.let { environment("DATAFRAME_BENCHMARK_ONLY", it) }
    System.getenv("DATAFRAME_BENCHMARK_DATASET_ONLY")?.let { environment("DATAFRAME_BENCHMARK_DATASET_ONLY", it) }
    // MOLAP alone on the operations it was slower on (HotspotBenchmark), the memory of both (MemoryBenchmark)
    for (name in listOf("HOTSPOT_BENCHMARK", "HOTSPOT_ONLY", "HOTSPOT_SECONDS", "MEMORY_BENCHMARK", "MEMORY_ROWS", "MEMORY_OUT")) System.getenv(name)?.let { environment(name, it) }
    // Kotlin DataFrame reads Parquet through Apache Arrow, whose memory needs java.nio opened
    jvmArgs("--add-opens=java.base/java.nio=ALL-UNNAMED")
    testLogging { showStandardStreams = true }
    // The comparison runs only when asked for by name (--tests '*DataFrameComparisonBenchmark*', as benchmark/run.sh
    // does), not with the other tests (allTests, test): it takes minutes
    if (gradle.startParameter.taskRequests.flatMap { it.args }.none { "DataFrameComparisonBenchmark" in it }) {
        filter.excludeTestsMatching("*DataFrameComparisonBenchmark")
    }
}
