/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals

/** The sources hold the listeners of their views weakly: a chain of views kept only by its last one still follows. */
class OperationsGarbageTest {
    @Test
    fun chainSurvivesGarbageCollection() {
        val source = LiveFrame(listOf("name" to String::class, "price" to Double::class))
        source.append(listOf("a", 3.0), listOf("b", 1.0))
        val last = source.filter { (it["price"] as Double) > 0.5 }.rename("price" to "cost").add("x") { 1 }
            .leftJoin(source.select("name"), "name").sortBy("cost").cache()
        assertEquals(2, last.rowCount)
        repeat(5) {
            System.gc()
            Thread.sleep(20)
        }
        source.append(listOf("c", 2.0))
        source["r0", "price"] = 0.1
        assertEquals<List<Any?>>(listOf("b", "c"), last.rows().map { last.getValueAt(it, "name") })
        assertEquals(listOf(1.0, 2.0), last.rows().map { last.getValueAt(it, "cost") })
    }
}
