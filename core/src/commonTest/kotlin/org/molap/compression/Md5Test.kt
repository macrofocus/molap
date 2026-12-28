/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** MD5: the digests of the test suite of RFC 1321, and lengths about the boundaries of its padding. */
class Md5Test {
    @Test
    fun theTestSuiteOfTheRfc() {
        for ((text, digest) in listOf(
            "" to "d41d8cd98f00b204e9800998ecf8427e",
            "a" to "0cc175b9c0f1b6a831c399e269772661",
            "abc" to "900150983cd24fb0d6963f7d28e17f72",
            "message digest" to "f96b697d7cb7938d525a2f31aaf161d0",
            "abcdefghijklmnopqrstuvwxyz" to "c3fcd3d76192e4007dfb496cca67e13b",
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789" to "d174ab98d277d9f5a5611c2c9f419d9f",
            "12345678901234567890123456789012345678901234567890123456789012345678901234567890" to "57edf4a22be3c955ac49da2e2107b67a",
        )) assertEquals(digest, Md5.hex(text.encodeToByteArray()), "MD5 of \"$text\"")
    }

    @Test
    fun aboutTheBoundariesOfThePadding() {
        // 55 bytes fit one block with the length, 56 need two
        assertEquals("ef1772b6dff9a122358552954ad0df65", Md5.hex(ByteArray(55) { 'a'.code.toByte() }))
        assertEquals("3b0c8ac703f828b04c6c197006d17218", Md5.hex(ByteArray(56) { 'a'.code.toByte() }))
        assertEquals("b06521f39153d618550606be297466d5", Md5.hex(ByteArray(63) { 'a'.code.toByte() }))
        assertEquals("014842d480b571495a4a0363793f7367", Md5.hex(ByteArray(64) { 'a'.code.toByte() }))
    }

    @Test
    fun aPartOfTheBytes() {
        val bytes = "xxabcyy".encodeToByteArray()
        assertEquals("900150983cd24fb0d6963f7d28e17f72", Md5.hex(bytes, 2, 3))
        assertEquals(16, Md5.digest(bytes).size)
        assertFailsWith<IllegalArgumentException> { Md5.digest(bytes, 5, 3) }
    }
}
