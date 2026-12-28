/*
 * Copyright (c) 2020 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
plugins {
    kotlin("multiplatform")
    id("maven-publish")
}
group = "org.molap"

kotlin {
    jvm() {
    }

    sourceSets {
        val jvmMain = getByName("jvmMain") {
            dependencies {
                api(project(":molap-jdbc"))
                // The SSH client: Apache-2, ~/.ssh/config, ProxyJump, ed25519 through the JDK
                api("org.apache.sshd:sshd-core:${project.property("sshdVersion")}")
                // The ed25519 keys (most of the keys of the users), which MINA reads with it only: CC0, 60 KB
                implementation("net.i2p.crypto:eddsa:0.3.0")
            }
        }
        val jvmTest = getByName("jvmTest") {
            dependencies {
                implementation(kotlin("test-junit"))
                // An H2 server reached through the tunnels of the tests
                implementation(project(":molap-jdbc-embedded"))
            }
        }
    }
}
