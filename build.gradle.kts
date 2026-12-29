/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinMultiplatform
import com.vanniktech.maven.publish.SourcesJar
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJsCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile
import org.jetbrains.kotlin.gradle.tasks.KotlinNativeCompile

plugins {
    kotlin("multiplatform") apply false
    id("org.jetbrains.dokka") apply false
    id("com.vanniktech.maven.publish.base") apply false
}

allprojects {
    group = "org.molap"
    version = providers.gradleProperty("molapVersion").get()

    repositories {
        mavenCentral()
        // NetCDF-Java (cdm-core), of molap-raster, which Maven Central does not have
        maven("https://artifacts.unidata.ucar.edu/repository/unidata-all/") {
            content { includeGroup("edu.ucar") }
        }
    }

    // Compiled for Java 17 whatever the JDK
    plugins.withType<JavaBasePlugin> {
        extensions.configure<JavaPluginExtension> {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
        }
    }
    tasks.withType<KotlinJvmCompile>().configureEach {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    tasks.withType<KotlinCompilationTask<*>>().configureEach {
        compilerOptions {
            freeCompilerArgs.addAll(
                "-Xexpect-actual-classes",
                "-Xwarning-level=NOTHING_TO_INLINE:disabled",
                "-Xwarning-level=PARAMETER_NAME_CHANGED_ON_OVERRIDE:disabled",
                "-Xwarning-level=DIFFERENT_NAMES_FOR_THE_SAME_PARAMETER_IN_SUPERTYPES:disabled",
            )
        }
    }
    tasks.withType<KotlinJsCompile>().configureEach {
        compilerOptions {
            target.set("es2015")
            optIn.addAll("kotlin.js.ExperimentalWasmJsInterop", "kotlin.js.ExperimentalJsExport")
            optIn.add(if (name.contains("Wasm")) "kotlin.wasm.ExperimentalWasmInterop" else "kotlin.js.ExperimentalJsStatic")
        }
    }

    // The klibs of JS, Wasm and native name their source files from the root of this repository, not by the path of the
    // folder they were built in
    val sourcesFrom = "-Xklib-relative-path-base=${rootDir.absolutePath}"
    tasks.withType<KotlinJsCompile>().configureEach { compilerOptions { freeCompilerArgs.add(sourcesFrom) } }
    tasks.withType<KotlinNativeCompile>().configureEach { compilerOptions { freeCompilerArgs.add(sourcesFrom) } }

    tasks.withType<Test>().configureEach {
        // The messages and the formats the tests expect
        systemProperty("user.language", "en")
        systemProperty("user.country", "US")
        maxHeapSize = "2g"
        // The native code some tests load (SQLite, the keychain of molap-jdbc)
        jvmArgs("--enable-native-access=ALL-UNNAMED")
    }
}

// The API reference (Dokka's HTML, one publication of :molap-api: ./gradlew :molap-api:dokkaGenerate)
subprojects {
    plugins.withId("org.jetbrains.dokka") {
        extensions.configure<org.jetbrains.dokka.gradle.DokkaExtension> {
            if (path != ":molap-api") dokkaSourceSets.configureEach {
                if (file("src/dokka/module.md").isFile) includes.from("src/dokka/module.md")
            }
            pluginsConfiguration.withType<org.jetbrains.dokka.gradle.engine.plugins.DokkaHtmlPluginParameters>().configureEach {
                customAssets.from(rootProject.file("core/src/dokka/logo-icon.svg"))
                customStyleSheets.from(rootProject.file("core/src/dokka/api-reference.css"))
                homepageLink.set("https://www.molap.org/")
                footerMessage.set("© Macrofocus GmbH · <a href=\"https://www.molap.org/\">MOLAP</a> · <a href=\"https://www.molap.org/documentation/\">Developer guide</a>")
            }
        }
    }
}

// The modules with the plugin maven-publish are published: to Maven Central and maven.macrofocus.com, signed, with their
// sources, a javadoc jar and an SBOM (gradle/publishing.gradle.kts, publish.sh)
subprojects {
    plugins.withId("maven-publish") {
        apply(plugin = "com.vanniktech.maven.publish.base")
        configure<com.vanniktech.maven.publish.MavenPublishBaseExtension> {
            publishToMavenCentral(automaticRelease = false)
            signAllPublications()
        }
        // The jars that Maven Central requires beside each artifact: the sources, and a javadoc jar with only a README that
        // leads to the API reference online. Dokka's HTML in the jar of every platform was 199 of the 275 MB of 2027.0.0,
        // over the size that Maven Central allows a publisher per month
        plugins.withId("org.jetbrains.kotlin.multiplatform") {
            afterEvaluate {
                configure<com.vanniktech.maven.publish.MavenPublishBaseExtension> {
                    configure(KotlinMultiplatform(javadocJar = JavadocJar.Empty(), sourcesJar = SourcesJar.Sources()))
                }
            }
            tasks.withType<com.vanniktech.maven.publish.tasks.JavadocJar>().configureEach {
                from(rootProject.file("gradle/javadoc/README.txt"))
            }
        }
        apply(from = rootProject.file("gradle/publishing.gradle.kts"))
        // The libraries whose types are in the public API are api dependencies (part of check)
        apply(from = rootProject.file("gradle/api-dependencies.gradle.kts"))
        extra["sbomLicenseExpression"] = "Apache-2.0"
        extra["sbomWebsite"] = "https://www.molap.org/"
        extra["sbomVcs"] = "https://github.com/macrofocus/molap"
        apply(from = rootProject.file("gradle/sbom.gradle.kts"))
    }
}

// The JDBC drivers downloaded on demand. A vendor module of molap-jdbc declares them in
// extra["jdbcDrivers"]: a list of maps with "id", "title", "artifacts" (Maven coordinates), "transitive" (default
// true), "licence", "licenceUrl" and "acceptance" (the user accepts the licence before the first download). Its
// task jdbcDriverManifest resolves them and writes META-INF/molap-jdbc/drivers.json into its resources (an artifact
// "group:name:version:classifier@<os>-<arch>" is that of one platform, e.g. the native libraries of DuckDB): the path of
// every file of the closure in a Maven repository, its size and SHA-256, which the applications check after the
// download. verifyJdbcDriverManifests compares each file with the SHA-1 Maven Central publishes for it.
subprojects {
    afterEvaluate {
        @Suppress("UNCHECKED_CAST")
        val specs = extensions.extraProperties.properties["jdbcDrivers"] as? List<Map<String, Any?>> ?: return@afterEvaluate
        val drivers = specs.map { spec ->
            val id = spec["id"] as String
            val configuration = configurations.create("jdbcDriver" + id.split('-', '_').joinToString("") { it.replaceFirstChar(Char::uppercase) }) {
                isCanBeConsumed = false
                isCanBeResolved = true
                isTransitive = spec["transitive"] as Boolean? ?: true
            }
            @Suppress("UNCHECKED_CAST")
            (spec["artifacts"] as List<String>).forEach { dependencies.add(configuration.name, it.substringBefore('@')) }
            spec to configuration
        }
        /** The platform of the artifacts of one platform, by their classifier. */
        fun platforms(spec: Map<String, Any?>): Map<String, String> =
            @Suppress("UNCHECKED_CAST")
            (spec["artifacts"] as List<String>).filter { '@' in it }.associate { it.substringBefore('@').split(':')[3] to it.substringAfter('@') }
        fun artifacts(configuration: Configuration) = configuration.resolvedConfiguration.resolvedArtifacts.sortedBy { it.file.name }.map { artifact ->
            val module = artifact.moduleVersion.id
            val name = module.name + "-" + module.version + (artifact.classifier?.let { "-$it" } ?: "") + "." + artifact.extension
            Triple(module.group.replace('.', '/') + "/" + module.name + "/" + module.version + "/" + name, artifact.file, module.version)
        }
        fun digest(file: File, algorithm: String): String =
            java.security.MessageDigest.getInstance(algorithm).digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        val generated = layout.buildDirectory.dir("generated/jdbc-drivers")
        val manifest = tasks.register("jdbcDriverManifest") {
            group = "build"
            description = "Writes the manifest of the JDBC drivers downloaded on demand"
            inputs.property("specs", specs.toString())
            inputs.files(drivers.map { it.second })
            outputs.dir(generated)
            doLast {
                fun quote(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
                val json = drivers.joinToString(",\n", "{\"drivers\": [\n", "\n]}\n") { (spec, configuration) ->
                    val files = artifacts(configuration)
                    val platforms = platforms(spec)
                    // The version of the driver: that of its first artifact
                    @Suppress("UNCHECKED_CAST")
                    val version = (spec["artifacts"] as List<String>).first().substringBefore('@').split(':')[2]
                    val licence = spec["licence"]?.let { name ->
                        ", \"licence\": {\"name\": ${quote(name.toString())}" + (spec["licenceUrl"]?.let { ", \"url\": ${quote(it.toString())}" } ?: "") +
                            ", \"acceptance\": ${spec["acceptance"] == true}}"
                    } ?: ""
                    "  {\"id\": ${quote(spec["id"] as String)}, \"title\": ${quote(spec["title"] as String)}, \"version\": ${quote(version)}$licence, \"files\": [\n" +
                        files.joinToString(",\n") { (path, file, _) ->
                            val platform = platforms.entries.firstOrNull { path.endsWith("-${it.key}.jar") }?.let { ", \"platform\": ${quote(it.value)}" }.orEmpty()
                            "    {\"path\": ${quote(path)}, \"sha256\": \"${digest(file, "SHA-256")}\", \"size\": ${file.length()}$platform}"
                        } +
                        "\n  ]}"
                }
                generated.get().file("META-INF/molap-jdbc/drivers.json").asFile.apply { parentFile.mkdirs() }.writeText(json)
            }
        }
        extensions.getByType<org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension>().sourceSets.getByName("jvmMain").resources.srcDir(manifest.map { generated.get().asFile })
        tasks.register("verifyJdbcDriverManifests") {
            group = "verification"
            description = "Checks the files of the JDBC drivers against the SHA-1 of Maven Central"
            doLast {
                for ((spec, configuration) in drivers) for ((path, file, _) in artifacts(configuration)) {
                    val published = java.net.URI("https://repo1.maven.org/maven2/$path.sha1").toURL().readText().trim().substringBefore(' ')
                    check(published.equals(digest(file, "SHA-1"), ignoreCase = true)) { "${spec["id"]}: $path differs from Maven Central" }
                    logger.lifecycle("${spec["id"]}: $path verified")
                }
            }
        }
    }
}

// ./gradlew checkLicenceHeaders: every source file says that it is under the Apache License 2.0, but those written by
// others, which keep their own header (NOTICE, THIRD-PARTY-NOTICES.txt). Part of :molap:check
val checkLicenceHeaders = tasks.register("checkLicenceHeaders") {
    group = "verification"
    description = "Fails if a source file has no licence header"
    val root = rootDir
    val sources = fileTree(root) {
        listOf("kt", "kts", "java", "scala", "mjs", "ts", "py", "R", "cs", "dart", "ex", "exs", "rs", "swift", "c", "h", "sh")
            .forEach { include("**/*.$it") }
        exclude("**/build/**", "**/node_modules/**", "**/target/**", "**/_build/**", "**/deps/**", "**/.*/**", "**/bin/Debug/**",
            "**/bin/Release/**", "**/obj/**", "**/__pycache__/**", "**/*.d.ts")
    }
    val others = listOf("org/molap/json/tree/", "org/molap/geometry/Geodesic.kt", "org/molap/geometry/PolygonArea.kt",
        "cube/KthSelector.kt", "cube/MedianOf3PivotingStrategy.kt", "cube/PivotingStrategyInterface.kt", "cube/UnivariateStatistics.kt")
    inputs.files(sources).withPathSensitivity(PathSensitivity.RELATIVE)
    doLast {
        val missing = sources.files.filter { file ->
            others.none { it in file.invariantSeparatorsPath } &&
                file.useLines { lines -> lines.take(12).none { "SPDX-License-Identifier: Apache-2.0" in it } }
        }
        check(missing.isEmpty()) { "No licence header (CONTRIBUTING.md) in:\n" + missing.joinToString("\n") { "  " + it.relativeTo(root).path } }
    }
}
project(":molap") { tasks.matching { it.name == "check" }.configureEach { dependsOn(checkLicenceHeaders) } }
