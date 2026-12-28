/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.embedded

import org.junit.Assume.assumeTrue
import org.molap.jdbc.SecretStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The keychain of the system (`-Dsecrets.keychain=true`: it writes to the login keychain of the user, an entry of the
 * service "Macrofocus test" removed at the end): a password kept, read, changed and removed.
 */
class SecretStoreTest {
    @Test
    fun keptReadChangedRemoved() {
        assumeTrue("-Dsecrets.keychain=true", System.getProperty("secrets.keychain") == "true")
        val store = SecretStore.system
        assumeTrue("No keychain", store.available)
        val service = "Macrofocus test"
        val account = "test-${System.nanoTime()}"
        try {
            assertNull(store.get(service, account))
            store.put(service, account, "s3cret ü")
            assertEquals("s3cret ü", store.get(service, account))
            store.put(service, account, "changed")
            assertEquals("changed", store.get(service, account))
        } finally {
            store.delete(service, account)
        }
        assertNull(store.get(service, account))
    }
}
