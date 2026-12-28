/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    kotlin("jvm")
    // Published with the releases, beside molap (the integration of MOLAP with Kotlin notebooks)
    id("maven-publish")
}
group = "org.molap"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
    withJavadocJar()
}

// The API of the kernel, in the public API (MolapJupyterIntegration is its JupyterIntegration): the kernel provides it,
// compileOnly as JetBrains' Jupyter plugin declares it, not another copy in the notebooks (checkApiDependencies)
extra["apiDependenciesProvided"] = listOf("org.jetbrains.kotlinx:kotlin-jupyter-api")

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
        }
    }
}

repositories {
    mavenCentral()
    // the compiler of the kernel of the test kit, a development build of Kotlin
    maven("https://packages.jetbrains.team/maven/p/kt/bootstrap/")
}

// MOLAP in Kotlin Notebook and Jupyter: its data frames shown as HTML tables, its packages imported
// (META-INF/kotlin-jupyter-libraries/libraries.json registers MolapJupyterIntegration)
dependencies {
    api(project(":molap"))
    compileOnly("org.jetbrains.kotlinx:kotlin-jupyter-api:0.19.0-958")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlin-jupyter-test-kit:0.19.0-958")
}
