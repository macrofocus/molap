/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.filter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The listeners of a filter when one of them fails. */
class FilterListenersTest {
    private class Failure(message: String) : RuntimeException(message)

    private fun <E> Filter<E>.listen(told: (FilterEvent<E>) -> Unit) = addFilterListener(object : FilterListener<E> {
        override fun filterChanged(event: FilterEvent<E>) = told(event)
    })

    /** Each of them is told; what the first one threw comes at the end. */
    @Test
    fun aListenerThatFails() {
        val filter = SimpleFilter<Int>()
        val told = ArrayList<String>()
        for (name in listOf("a", "b", "c")) filter.listen { event ->
            told.add("$name ${event.filtered.toList()}")
            if (name != "c") throw Failure(name)
        }
        assertEquals("a", assertFailsWith<Failure> { filter.setFiltered(1, true, this) }.message)
        assertEquals(listOf("a [1]", "b [1]", "c [1]"), told)
    }

    /** Two filters kept in sync stay so after a listener of one of them failed. */
    @Test
    fun twoFiltersInSyncAfterAListenerFailed() {
        val a = SimpleFilter<Int>()
        val b = SimpleFilter<String>()
        val coordinator = object : AbstractFilterCoordinator<Int, String>(a, b) {
            override fun a2b(b: Int): String? = b.toString()
            override fun b2a(a: String): Int? = a.toInt()
        }
        var fails = true
        a.listen { if (fails) throw Failure("a") }
        b.listen { if (fails) throw Failure("b") }
        assertFailsWith<Failure> { a.setFiltered(1, true, this) }
        assertFailsWith<Failure> { b.setFiltered("2", true, this) }
        fails = false
        a.setFiltered(3, true, this)
        assertEquals(listOf(true, true, true), listOf(1, 2, 3).map { a.isFiltered(it) })
        assertEquals(listOf(true, true, true), listOf("1", "2", "3").map { b.isFiltered(it) })
        coordinator.dispose()
    }

    /** Also after an element of one of them for which that of the other could not be found. */
    @Test
    fun twoFiltersInSyncAfterAnElementNotFound() {
        val a = SimpleFilter<Int>()
        val b = SimpleFilter<String>()
        val coordinator = object : AbstractFilterCoordinator<Int, String>(a, b) {
            override fun a2b(b: Int): String? = if (b == 7) throw Failure("a2b") else b.toString()
            override fun b2a(a: String): Int? = if (a == "8") throw Failure("b2a") else a.toInt()
        }
        assertEquals("a2b", assertFailsWith<Failure> { a.setFiltered(7, true, this) }.message)
        a.setFiltered(1, true, this)
        assertEquals("b2a", assertFailsWith<Failure> { b.setFiltered("8", true, this) }.message)
        b.setFiltered("2", true, this)
        assertEquals(listOf(true, true), listOf(1, 2).map { a.isFiltered(it) })
        assertEquals(listOf(true, true), listOf("1", "2").map { b.isFiltered(it) })
        // One that comes back
        assertEquals("a2b", assertFailsWith<Failure> { a.setFiltered(7, false, this) }.message)
        a.setFiltered(1, false, this)
        assertEquals(false, b.isFiltered("1"))
        coordinator.dispose()
    }
}
