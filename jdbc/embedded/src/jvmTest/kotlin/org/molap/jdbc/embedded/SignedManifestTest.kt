/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.embedded

import org.molap.jdbc.JdbcDrivers
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A signed manifest: its signature checked, an older one refused. */
class SignedManifestTest {
    private val trusted = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    private fun sign(json: String, key: PrivateKey): String =
        Base64.getEncoder().encodeToString(Signature.getInstance("Ed25519").apply { initSign(key); update(json.toByteArray()) }.sign())

    private fun manifest(issued: Long, version: String) = """
        {"issued": $issued, "drivers": [{"id": "hsqldb", "title": "HSQLDB", "version": "$version",
          "files": [{"path": "org/hsqldb/hsqldb/$version/hsqldb-$version.jar", "sha256": "${"0".repeat(64)}", "size": 1}]}]}
    """.trimIndent()

    @Test
    fun signatureAndAge() {
        val keys = listOf(trusted.public)
        val issued = JdbcDrivers.issued + 1_000
        val newer = manifest(issued, "9.9.9")
        // Signed by another key, or changed after it was signed: refused
        assertFalse(JdbcDrivers.useSignedManifest(newer, sign(newer, other.private), keys))
        assertFalse(JdbcDrivers.useSignedManifest(newer.replace("9.9.9", "6.6.6"), sign(newer, trusted.private), keys))
        assertFalse(JdbcDrivers.useSignedManifest(newer, "not base64!", keys))

        assertTrue(JdbcDrivers.useSignedManifest(newer, sign(newer, trusted.private), keys))
        assertEquals("9.9.9", JdbcDrivers.manifests.getValue("hsqldb").version)
        assertEquals(issued, JdbcDrivers.issued)
        // An older one, even signed: refused (no going back to drivers with flaws)
        val older = manifest(issued - 10, "1.0.0")
        assertFalse(JdbcDrivers.useSignedManifest(older, sign(older, trusted.private), keys))
        assertEquals("9.9.9", JdbcDrivers.manifests.getValue("hsqldb").version)
    }

    @Test
    fun publicKeys() {
        val text = "# a comment\n\n" + Base64.getEncoder().encodeToString(trusted.public.encoded) + "\nnot a key\n"
        assertEquals(listOf(trusted.public), JdbcDrivers.publicKeys(text))
    }
}
