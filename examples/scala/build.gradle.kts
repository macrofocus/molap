/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    scala
}
group = "org.molap"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// The Scala 3 examples of the MOLAP developer guide (src/docs/asciidoc) and website (www/www-molap): MOLAP's
// Kotlin API and org.molap.api.Frame called from Scala, each example between `// tag::<name>[]` and `// end::<name>[]`,
// included by the guide and the site and proven to run by the assertions of its test (JUnit 6).
dependencies {
    implementation("org.scala-lang:scala3-library_3:3.10.1")
    testImplementation(project(":molap"))
    testImplementation(project(":molap-csv"))
    testImplementation(project(":molap-api"))
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<ScalaCompile>().configureEach {
    scalaCompileOptions.additionalParameters = listOf("-deprecation", "-feature", "-release:17")
}

tasks.test {
    useJUnitPlatform()
}
