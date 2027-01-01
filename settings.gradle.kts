/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }

    val kotlinVersion = providers.gradleProperty("kotlinVersion").get()
    val dokkaVersion = providers.gradleProperty("dokkaVersion").get()
    val mavenPublishVersion = providers.gradleProperty("mavenPublishVersion").get()

    plugins {
        kotlin("multiplatform") version kotlinVersion apply false
        id("org.jetbrains.dokka") version dokkaVersion apply false
        // The jars and the signing of the publications (build.gradle.kts, gradle/publishing.gradle.kts)
        id("com.vanniktech.maven.publish.base") version mavenPublishVersion apply false
    }
}

rootProject.name = "molap-build"

// The core of MOLAP and the modules that are published
include("molap")
project(":molap").projectDir = file("core")
for ((name, directory) in listOf(
    "molap-arrow" to "arrow",
    "molap-csv" to "csv",
    "molap-api" to "api",
    "molap-geojson" to "geojson",
    "molap-graphfiles" to "graphfiles",
    "molap-shapefile" to "shapefile",
    "molap-raster" to "raster",
    "molap-excel" to "excel",
    "molap-jdbc" to "jdbc",
    "molap-jdbc-postgresql" to "jdbc/postgresql",
    "molap-jdbc-mysql" to "jdbc/mysql",
    "molap-jdbc-sqlserver" to "jdbc/sqlserver",
    "molap-jdbc-sqlite" to "jdbc/sqlite",
    "molap-jdbc-embedded" to "jdbc/embedded",
    "molap-jdbc-ssh" to "jdbc/ssh",
    "molap-jdbc-oracle" to "jdbc/oracle",
    "molap-jdbc-db2" to "jdbc/db2",
    "molap-jdbc-duckdb" to "jdbc/duckdb",
    "molap-jdbc-clickhouse" to "jdbc/clickhouse",
    "molap-jdbc-snowflake" to "jdbc/snowflake",
    "molap-jdbc-bigquery" to "jdbc/bigquery",
    "molap-jdbc-databricks" to "jdbc/databricks",
    "molap-jdbc-redshift" to "jdbc/redshift",
    "molap-jdbc-trino" to "jdbc/trino",
    "molap-jdbc-hive" to "jdbc/hive",
    "molap-jdbc-others" to "jdbc/others",
    "molap-postgresql" to "postgresql",
    "molap-ksp" to "ksp",
    "molap-jupyter" to "jupyter",
)) {
    include(name)
    project(":$name").projectDir = file(directory)
}

// Not published to Maven: the tests of the KSP processor, the Python package, the examples of the documentation (each a
// test) and the benchmarks
for ((name, directory) in listOf(
    "molap-python" to "bindings/python",
    "molap-ksp-test" to "ksp-test",
    "molap-examples-kotlin" to "examples/kotlin",
    "molap-examples-java" to "examples/java",
    "molap-benchmark-java" to "benchmark/languages/java",
    "molap-benchmark-wasm" to "benchmark/languages/wasm",
    "molap-examples-scala" to "examples/scala",
    "molap-benchmark-scala" to "benchmark/languages/scala",
    "molap-benchmark-kotlin-dataframe" to "benchmark/kotlin-dataframe",
    "molap-benchmark-db" to "benchmark/db-benchmark/jvm",
    "molap-benchmark-timeseries" to "benchmark/timeseries/jvm",
    "molap-benchmark-networks" to "benchmark/networks",
    "molap-benchmark-raster" to "benchmark/raster/jvm",
)) {
    include(name)
    project(":$name").projectDir = file(directory)
}
