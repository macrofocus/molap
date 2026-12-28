/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json

import kotlin.test.Test
import kotlin.test.assertEquals

/** The objects of JavaScript in the cells of a data frame, as [toJson] writes them. */
class PlainObjectsTest {
    @Test
    fun asJson() {
        assertEquals("""{"b":[1.5,"x",null,true],"":{"c":{}}}""", cellToJson(JSON.parse<Any>("""{"b":[1.5,"x",null,true],"":{"c":{}}}""")))
        assertEquals("""[{"a":1},[2,null]]""", cellToJson(JSON.parse<Any>("""[{"a":1},[2,null]]""")))
    }

    /** An object that JSON cannot hold is written as its text, and does not fail the rows. */
    @Test
    fun withoutJson() {
        val cyclic: dynamic = js("({})")
        cyclic.self = cyclic
        assertEquals("\"[object Object]\"", cellToJson(cyclic))
        assertEquals("""["[object Object]",1]""", cellToJson(arrayOf<Any?>(js("({a: BigInt(1)})"), 1)))
        assertEquals("\"[object Object]\"", cellToJson(js("({toJSON: function() { return undefined; }})")))
    }
}
