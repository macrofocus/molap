/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    kotlin("jvm")
    id("com.google.devtools.ksp") version "2.3.16"
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// The interfaces of the tests annotated @ColumnSchema, processed by molap-ksp (MolapKspTest)
dependencies {
    testImplementation(project(":molap"))
    testImplementation(kotlin("test"))
    kspTest(project(":molap-ksp"))
}
