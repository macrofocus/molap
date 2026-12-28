/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    kotlin("jvm")
    id("com.google.devtools.ksp") version "2.3.16"
}
group = "org.molap"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// The Kotlin examples of the MOLAP developer guide (src/docs/asciidoc) and website (www/www-molap): one test
// class per topic of the guide, each example between `// tag::<name>[]` and `// end::<name>[]`, included by the guide
// and the site and proven to run by its assertions.
dependencies {
    testImplementation(project(":molap"))
    testImplementation(project(":molap-csv"))
    testImplementation(project(":molap-excel"))
    testImplementation(project(":molap-arrow"))
    testRuntimeOnly("org.apache.arrow:arrow-memory-unsafe:20.0.0")
    testImplementation(project(":molap-geojson"))
    testImplementation(project(":molap-graphfiles"))
    testImplementation(project(":molap-raster"))
    // the rasters are read by functions that suspend
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:${project.property("coroutinesVersion")}")
    testImplementation(project(":molap-jdbc"))
    testImplementation(project(":molap-jdbc-sqlite"))
    testImplementation("org.xerial:sqlite-jdbc:${project.property("sqliteJdbcVersion")}")
    testImplementation(kotlin("test"))
    // the typed schemas of the interfaces annotated @ColumnSchema (TypedSchemas.kt)
    kspTest(project(":molap-ksp"))
}

// The small rasters read by Rasters.kt: those of the tests of molap-raster
tasks.processTestResources {
    from(project(":molap-raster").file("src/jvmTest/resources")) {
        include("zarr/climate_v3.zarr/**", "geotiff/wgs84_cog.tif", "netcdf/climate_nc4.nc")
        eachFile { path = path.replaceFirst(Regex("rasters/\\w+/"), "rasters/") }
        includeEmptyDirs = false
        into("rasters")
    }
}

tasks.test {
    useJUnitPlatform()
    // Arrow's allocator on Unsafe (that on Netty fails on JDK 25), as in molap-arrow
    jvmArgs("--add-opens", "java.base/java.nio=ALL-UNNAMED", "-Darrow.allocation.manager.type=Unsafe")
}
