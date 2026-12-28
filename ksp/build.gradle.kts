/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    kotlin("jvm")
    // Published with the releases, beside molap (the processor of @ColumnSchema)
    id("maven-publish")
}
group = "org.molap"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
    withJavadocJar()
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
        }
    }
}

// The processor of the interfaces annotated @ColumnSchema (org.molap.dataframe.schema.kt): for each, an object of
// typed column keys and its schema, and the functions reading the rows as the interface. Applied with KSP:
// plugins { id("com.google.devtools.ksp") }; dependencies { ksp(project(":molap-ksp")) } (kspCommonMainMetadata,
// kspJvm, kspJs… for a multiplatform module)
dependencies {
    // api: the processor and its provider are KSP's SymbolProcessor and SymbolProcessorProvider
    api("com.google.devtools.ksp:symbol-processing-api:${project.property("kspVersion")}")
}
