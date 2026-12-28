/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
// What the published modules of MOLAP share: the POM that Maven Central requires (name, description, URL, licence,
// developers, SCM), the repository of Macrofocus (maven.macrofocus.com, named "macrofocus"), and the signing through gpg.
// Applied by the root build.gradle.kts after com.vanniktech.maven.publish.base, which adds Maven Central
// (publishToMavenCentral) and signs every publication.
import java.util.Properties

// From local.properties beside or above this build, or else from the Gradle properties (~/.gradle/gradle.properties)
val local = Properties().apply {
    listOf("../local.properties", "local.properties").map { rootDir.resolve(it) }.filter { it.isFile }
        .forEach { f -> f.inputStream().use { load(it) } }
}
fun secret(name: String): String? = local[name] as String? ?: providers.gradleProperty(name).orNull

configure<PublishingExtension> {
    repositories {
        // ./gradlew publishAllPublicationsToMacrofocusRepository
        maven("https://maven.macrofocus.com/releases") {
            name = "macrofocus"
            credentials {
                username = secret("reposilite.user")
                password = secret("reposilite.password")
            }
        }
    }
    publications.withType<MavenPublication>().configureEach {
        val publication = this
        pom {
            name.set(provider { publication.artifactId })
            description.set(provider { project.description ?: "The module ${project.name} of MOLAP, the data frame library of Kotlin Multiplatform" })
            url.set("https://www.molap.org/")
            inceptionYear.set("2010")
            licenses {
                license {
                    name.set("Apache License, Version 2.0")
                    url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    distribution.set("repo")
                }
            }
            organization {
                name.set("Macrofocus GmbH")
                url.set("https://www.macrofocus.com/")
            }
            developers {
                developer {
                    id.set("macrofocus")
                    name.set("Macrofocus GmbH")
                    email.set("info@macrofocus.com")
                    organization.set("Macrofocus GmbH")
                    organizationUrl.set("https://www.macrofocus.com/")
                }
                developer {
                    id.set("luc.girardin")
                    name.set("Luc Girardin")
                    url.set("https://www.girardin.org/luc/")
                    organization.set("Macrofocus GmbH")
                    organizationUrl.set("https://www.macrofocus.com/")
                }
            }
            scm {
                url.set("https://github.com/macrofocus/molap")
                connection.set("scm:git:https://github.com/macrofocus/molap.git")
                developerConnection.set("scm:git:ssh://git@github.com/macrofocus/molap.git")
            }
        }
    }
}

// The key: in memory (signingInMemoryKey, signingInMemoryKeyPassword, as a CI would give them through
// ORG_GRADLE_PROJECT_ variables), which com.vanniktech.maven.publish reads itself; else through gpg, with Gradle's own
// properties signing.gnupg.keyName, .passphrase and .homeDir (~/.gradle/gradle.properties: the key "Macrofocus GmbH
// (Maven Central)" of ~/.macrofocus/signing/gpg). Without either, the publications are not signed, which Maven Central
// refuses but maven.macrofocus.com and mavenLocal accept.
plugins.withId("signing") {
    val inMemory = providers.gradleProperty("signingInMemoryKey").isPresent
    val gpg = providers.gradleProperty("signing.gnupg.keyName").isPresent
    configure<SigningExtension> {
        if (!inMemory && gpg) useGpgCmd()
        isRequired = inMemory || gpg
    }
    // One gpg at a time: its agent fails when the hundred publications of MOLAP are signed in parallel
    val oneSigner = gradle.sharedServices.registerIfAbsent("oneSigner", OneSigner::class) { maxParallelUsages.set(1) }
    tasks.withType<Sign>().configureEach { usesService(oneSigner) }
}

abstract class OneSigner : org.gradle.api.services.BuildService<org.gradle.api.services.BuildServiceParameters.None>
