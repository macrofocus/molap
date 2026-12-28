/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.selection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a selection holds and tells of its changes, whatever the elements that it is given, and whoever listens. */
class SelectionTest {
    /** Tells what [selection] holds after [change], and the elements that its events tell. */
    private fun <E> told(selection: MutableSelection<E>, change: (MutableSelection<E>) -> Unit): Pair<List<E>, List<Set<E>>> {
        val events = ArrayList<Set<E>>()
        val listener = object : SelectionListener<E> {
            override fun selectionChanged(event: SelectionEvent<E>) {
                events.add(event.affected.toSet())
            }
        }
        selection.addSelectionListener(listener)
        change(selection)
        selection.removeSelectionListener(listener)
        return selection.toList() to events
    }

    /** Elements that can be gone through only once. */
    private fun <E> once(vararg elements: E): Iterable<E> = sequenceOf(*elements).constrainOnce().asIterable()

    @Test
    fun anElementGivenTwice() {
        for (given in listOf<(MutableSelection<Int>, List<Int>) -> Unit>({ s, l -> s.setSelectedIterable(l) }, { s, l -> s.setSelectedElements(*l.toTypedArray()) })) {
            assertEquals(listOf(1) to listOf(setOf(1)), told(SimpleSelection()) { given(it, listOf(1, 1)) }, "not selected before")
            assertEquals(listOf(3, 2) to listOf(setOf(1, 3)), told(SimpleSelection(1, 2)) { given(it, listOf(3, 2, 3, 2)) }, "one of them selected before")
            assertEquals(listOf(1, 2) to emptyList(), told(SimpleSelection(1, 2)) { given(it, listOf(2, 1, 2)) }, "all of them selected before")
        }
        assertEquals(listOf(1, 2) to listOf(setOf(2)), told(SimpleSelection(1)) { it.setSelectedIterableState(listOf(2, 1, 2), true) })
        assertEquals(listOf(1) to listOf(setOf(2)), told(SimpleSelection(1, 2)) { it.setSelectedElementsState(false, 2, 2, 3) })
    }

    @Test
    fun elementsGivenOnlyOnce() {
        assertEquals(listOf(2, 3) to listOf(setOf(1, 3)), told(SimpleSelection(1, 2)) { it.setSelectedIterable(once(2, 3)) })
        assertEquals(listOf(1, 2, 3) to listOf(setOf(3)), told(SimpleSelection(1, 2)) { it.setSelectedIterableState(once(2, 3), true) })
    }

    /** The selection itself, the set of its elements, and what is read from it on the way. */
    @Test
    fun theElementsOfTheSelectionItself() {
        assertEquals(listOf(1, 2, 3) to emptyList(), told(SimpleSelection(1, 2, 3)) { it.setSelectedIterable(it) })
        assertEquals(listOf(1, 2, 3) to emptyList(), told(SimpleSelection(1, 2, 3)) { it.setSelectedIterable(it.selectedSet) })
        assertEquals(listOf(1, 3) to listOf(setOf(2)), told(SimpleSelection(1, 2, 3)) { s -> s.setSelectedIterable(s.asSequence().filter { it != 2 }.asIterable()) })
        assertEquals(listOf(1, 2, 3, 4) to listOf(setOf(4)), told(SimpleSelection(1, 2, 3)) { s -> s.setSelectedIterableState(s.asSequence().map { it + 1 }.asIterable(), true) })
        for (elements in listOf<(MutableSelection<Int>) -> Iterable<Int>>({ it }, { it.selectedSet })) {
            assertEquals(emptyList<Int>() to listOf(setOf(1, 2, 3)), told(SimpleSelection(1, 2, 3)) { assertTrue(it.setSelectedIterableState(elements(it), false)) })
        }
    }

    @Test
    fun noElement() {
        assertEquals(emptyList<Int>() to listOf(setOf(1, 2)), told(SimpleSelection(1, 2)) { it.setSelectedIterable(emptyList()) })
        assertEquals(emptyList<Int>() to emptyList(), told(SimpleSelection<Int>()) { it.setSelectedElements() })
        assertEquals(listOf(1) to emptyList(), told(SimpleSelection(1)) { assertFalse(it.setSelectedIterableState(emptyList(), true)) })
    }

    /** Null is never selected: as the only element, it clears the selection. */
    @Test
    fun nullElements() {
        fun selection(vararg elements: Int?) = SimpleSelection(*elements)
        assertEquals(emptyList<Int?>() to listOf(setOf<Int?>(1)), told(selection(1)) { it.setSelectedElement(null) })
        assertEquals(emptyList<Int?>() to listOf(setOf<Int?>(1)), told(selection(1)) { it.setSelectedIterable(listOf(null)) })
        assertEquals(listOf<Int?>(2) to listOf(setOf<Int?>(1, 2)), told(selection(1)) { it.setSelectedElements(null, 2, null) })
        assertEquals(listOf<Int?>(1) to emptyList(), told(selection(1)) { assertFalse(it.setSelectedIterableState(listOf(null), true)) })
        assertFalse(selection(null).isActive)
    }

    /** An element is deselected without going through all those selected, whatever the set of the platform. */
    @Test
    fun elementsDeselectedOneByOne() {
        val n = 100_000
        val selection = SimpleSelection<Int>()
        selection.setSelectedIterable(0 until n)
        for (element in 0 until n) selection.setSelectedElementsState(false, element)
        assertEquals(0, selection.selectedCount)
    }

    private class Failure(message: String) : RuntimeException(message)

    /** Each listener is told, also after one that fails; what the first one threw comes at the end. */
    @Test
    fun aListenerThatFails() {
        val selection = SimpleSelection<Int>()
        val told = ArrayList<String>()
        fun listener(name: String, fails: Boolean) = object : SelectionListener<Int> {
            override fun selectionChanged(event: SelectionEvent<Int>) {
                told.add(name)
                if (fails) throw Failure(name)
            }
        }
        val weak = listener("weak", true)
        selection.addSelectionListener(listener("a", false))
        selection.addWeakSelectionListener(weak)
        selection.addSelectionListener(listener("b", true))
        selection.addSelectionListener(listener("c", false))
        assertEquals("weak", assertFailsWith<Failure> { selection.setSelectedIterable(listOf(1, 2)) }.message)
        assertEquals(listOf("a", "weak", "b", "c"), told)
        assertEquals(listOf(1, 2), selection.toList())
        selection.removeSelectionListener(weak)
        assertEquals("b", assertFailsWith<Failure> { selection.clearSelection() }.message)
        assertEquals(listOf("a", "weak", "b", "c", "a", "b", "c"), told)
    }

    /** The same of a single selection, whose listeners are of two kinds. */
    @Test
    fun aListenerOfASingleSelectionThatFails() {
        val selection = SimpleSingleSelection<Int>()
        val told = ArrayList<String>()
        fun single(name: String, fails: Boolean) = selection.addSingleSelectionListener(object : SingleSelectionListener<Int> {
            override fun selectionChanged(event: SingleSelectionEvent<Int>) {
                told.add("$name ${event.currentSelection}")
                if (fails) throw Failure(name)
            }
        })
        single("a", true)
        single("b", false)
        selection.addSelectionListener(object : SelectionListener<Int> {
            override fun selectionChanged(event: SelectionEvent<Int>) {
                told.add("c ${event.affected}")
                throw Failure("c")
            }
        })
        assertEquals("a", assertFailsWith<Failure> { selection.selected = 1 }.message)
        assertEquals(listOf("a 1", "b 1", "c [1]"), told)
    }

    /** An error is thrown at once: that of a full stack would come again from each of those left. */
    @Test
    fun aListenerThatFailsWithAnError() {
        val selection = SimpleSelection<Int>()
        var told = 0
        for (fails in listOf(true, false)) selection.addSelectionListener(object : SelectionListener<Int> {
            override fun selectionChanged(event: SelectionEvent<Int>) {
                told++
                if (fails) throw Error("fails")
            }
        })
        assertFailsWith<Error> { selection.setSelectedElement(1) }
        assertEquals(1, told)
    }
}
