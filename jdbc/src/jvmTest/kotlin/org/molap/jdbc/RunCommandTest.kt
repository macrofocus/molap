/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The commands of the keyring (secret-tool) do not block for ever. */
class RunCommandTest {
    @Test
    fun givesTheStatusAndTheOutput() {
        assertEquals(0 to "secret", runCommand(listOf("cat"), "secret"))
        assertEquals(3, runCommand(listOf("sh", "-c", "echo oops >&2; exit 3"), null).first)
    }

    /** A command that does not end (a locked keyring waiting to be unlocked) times out, its output still open. */
    @Test
    fun timesOutOnACommandThatDoesNotEnd() {
        val start = System.nanoTime()
        assertEquals(-1 to "", runCommand(listOf("sh", "-c", "echo partial; exec sleep 30"), null, timeoutSeconds = 1))
        assertTrue(System.nanoTime() - start < 10_000_000_000L, "${(System.nanoTime() - start) / 1_000_000} ms")
    }
}
