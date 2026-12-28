/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.serialization

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

/**
 * Lengths read from a stream allocate no more than the stream could fill: a few
 * bytes declaring 2^31-1 elements are refused before anything is allocated, rather than with an OutOfMemoryError.
 */
class JavaSerializationLimitsTest {
    private val header = bytes(0xAC, 0xED, 0x00, 0x05)

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun utf(text: String) = bytes(0, text.length) + text.encodeToByteArray()

    /** TC_ARRAY of a new class description named [type] (no fields, no superclass), followed by [size]. */
    private fun array(type: String, size: Int) = header + bytes(0x75, 0x72) + utf(type) + ByteArray(8) + bytes(0x02, 0, 0, 0x78, 0x70) + int(size)

    private fun int(value: Int) = bytes(value ushr 24, value ushr 16, value ushr 8, value)

    @Test
    fun anArrayLongerThanTheStreamIsRefused() {
        for (type in listOf("[B", "[Z", "[S", "[C", "[I", "[J", "[F", "[D", "[Ljava.lang.Object;")) {
            assertFailsWith<IllegalArgumentException>(type) { SerializationInput(array(type, Int.MAX_VALUE)).readContent() }
            assertFailsWith<IllegalArgumentException>(type) { SerializationInput(array(type, -1)).readContent() }
        }
        // As many as there are
        assertContentEquals(intArrayOf(7, 8), SerializationInput(array("[I", 2) + int(7) + int(8)).readContent() as IntArray)
        // One element short
        assertFailsWith<IllegalArgumentException> { SerializationInput(array("[J", 2) + ByteArray(15)).readContent() }
    }

    @Test
    fun otherLengthsAreCheckedToo() {
        // A long string of 2^31-1 bytes, and of 2^32 + 3 (not 3)
        assertFailsWith<IllegalArgumentException> { SerializationInput(header + bytes(0x7C) + int(0) + int(Int.MAX_VALUE) + "abc".encodeToByteArray()).readContent() }
        assertFailsWith<IllegalArgumentException> { SerializationInput(header + bytes(0x7C) + int(1) + int(3) + "abc".encodeToByteArray()).readContent() }
        // A proxy class of 2^31-1 interfaces
        assertFailsWith<IllegalArgumentException> { SerializationInput(header + bytes(0x76, 0x7D) + int(Int.MAX_VALUE)).readContent() }
        // A block of data longer than the stream, and of a negative length, in the content of an object
        val input = SerializationInput(header + bytes(0x7A) + int(Int.MAX_VALUE) + bytes(1, 2, 3))
        assertFailsWith<IllegalArgumentException> { input.readFully(3) }
        assertFailsWith<IllegalArgumentException> { SerializationInput(header + bytes(0x7A) + int(-5)).readInt() }
        // Reading more data than the stream has
        assertFailsWith<IllegalArgumentException> { SerializationInput(header + bytes(0x77, 3, 1, 2, 3)).readFully(Int.MAX_VALUE) }
    }
}
