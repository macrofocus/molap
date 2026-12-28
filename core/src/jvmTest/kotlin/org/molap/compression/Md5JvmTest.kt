/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals

/** MD5 of common code against that of the JVM (java.security), over every length up to five blocks. */
class Md5JvmTest {
    @Test
    fun asTheJvm() {
        val random = Random(1321)
        for (length in 0..300) {
            val bytes = random.nextBytes(length)
            assertContentEquals(MessageDigest.getInstance("MD5").digest(bytes), Md5.digest(bytes), "$length bytes")
        }
        val big = random.nextBytes(1_000_003)
        assertContentEquals(MessageDigest.getInstance("MD5").digest(big), Md5.digest(big), "a million bytes")
    }
}
