/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    java
}
group = "org.molap"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// The Java examples of the MOLAP developer guide (src/docs/asciidoc) and website (www/www-molap): MOLAP's Kotlin
// API called from Java, each example between `// tag::<name>[]` and `// end::<name>[]`, included by the guide and the
// site and proven to run by the assertions of its test.
dependencies {
    testImplementation(project(":molap"))
    testImplementation(project(":molap-csv"))
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}
