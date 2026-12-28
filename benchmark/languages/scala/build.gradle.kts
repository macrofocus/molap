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

// MOLAP against Spark in local mode, from Scala 3: the common benchmark of benchmark/languages (README.md).
// Spark is built for Scala 2.13 only; Scala 3 uses its _2.13 artifacts (the untyped DataFrame API, no encoders).
//   ./gradlew :molap-benchmark-scala:bench
// writes benchmark/results/languages/scala-spark.json; -PbenchJavaHome=<JDK> runs it on another JDK.
val sparkVersion = "4.3.0"

// The repository of MOLAP, whichever build runs this
val molapDir: File = projectDir.resolve("../../..").normalize()

dependencies {
    implementation("org.scala-lang:scala3-library_3:3.10.1")
    implementation(project(":molap"))
    implementation(project(":molap-csv"))
    implementation(project(":molap-api"))
    implementation("org.apache.spark:spark-sql_2.13:$sparkVersion")
}

tasks.withType<ScalaCompile>().configureEach {
    scalaCompileOptions.additionalParameters = listOf("-release:17")
}

tasks.register<JavaExec>("bench") {
    group = "benchmark"
    description = "MOLAP against Spark (local mode) on the common benchmark; writes scala-spark.json"
    mainClass.set(project.findProperty("benchMain") as String? ?: "org.molap.benchmark.SparkBenchmark")
    classpath = sourceSets["main"].runtimeClasspath
    val javaHome = project.findProperty("benchJavaHome") as String?
    if (javaHome != null) executable("$javaHome/bin/java")
    // the options of Spark's launcher for JDK 17+ (JavaModuleOptions), Spark being run here without spark-submit
    jvmArgs(
        "-Xmx16g", "-XX:+UseG1GC",
        "-XX:+IgnoreUnrecognizedVMOptions",
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED",
        "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
        "--add-opens=java.base/java.io=ALL-UNNAMED",
        "--add-opens=java.base/java.net=ALL-UNNAMED",
        "--add-opens=java.base/java.nio=ALL-UNNAMED",
        "--add-opens=java.base/java.util=ALL-UNNAMED",
        "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
        "--add-opens=java.base/java.util.concurrent.atomic=ALL-UNNAMED",
        "--add-opens=java.base/jdk.internal.ref=ALL-UNNAMED",
        "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
        "--add-opens=java.base/sun.nio.cs=ALL-UNNAMED",
        "--add-opens=java.base/sun.security.action=ALL-UNNAMED",
        "--add-opens=java.base/sun.util.calendar=ALL-UNNAMED",
        "-Djdk.reflect.useDirectMethodHandle=false",
        "-Dio.netty.tryReflectionSetAccessible=true",
        "--enable-native-access=ALL-UNNAMED",
    )
    val root = molapDir
    args(
        File(root, "build/dataframe-benchmark/dataset.csv").absolutePath,
        File(root, "benchmark/results/languages/scala-spark.json").absolutePath,
        sparkVersion,
    )
    // Spark's scratch files (spark-warehouse, metastore_db, derby.log) in the build directory, not in the repository
    workingDir = layout.buildDirectory.dir("bench").get().asFile.also { it.mkdirs() }
}
