/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.selection

import org.molap.platform.concurrentLinkedHashSet

/**
 * Default data model for multiple selection. Selecting a null value is treated as clearing the selection.
 *
 * @param E the type of elements that can be selected
 * @author Luc Girardin
 */
class SimpleSelection<E>() : AbstractMutableSelection<E>(), MutableSelection<E> {
    private val selected: MutableSet<E>

    constructor(vararg selected: E) : this() {
        for (element in selected) {
            if (element != null) this.selected.add(element)
        }
    }

    override fun clearSelection(): Boolean {
        return if (isEnabled && isActive) {
            val changes: MutableSet<E> = HashSet()
            changes.addAll(selected)
            selected.clear()
            notifySelectedChanged(SimpleSelectionEvent<E>(this, changes))
            true
        } else {
            false
        }
    }

    override val isActive: Boolean
        get() = !selected.isEmpty() && isEnabled

    override fun isSelected(element: E?): Boolean {
        return element != null && selected.contains(element)
    }

    override fun setSelectedElement(e: E) {
        if (isEnabled) {
            if (e != null) {
                val changes: MutableSet<E> = HashSet()
                for (element in selected) {
                    changes.add(element)
                }
                if (!isSelected(e)) {
                    changes.add(e)
                    selected.add(e)
                } else {
                    changes.remove(e)
                }
                if (changes.size > 0) {
                    selected.clear()
                    selected.add(e)
                    notifySelectedChanged(SimpleSelectionEvent<E>(this, changes))
                }
            } else {
                clearSelection()
            }
        }
    }

    override fun setSelectedState(element: E, selected: Boolean) {
        if (isEnabled && element != null) {
            if (selected) {
                if (!isSelected(element)) {
                    val changes: MutableSet<E> = HashSet()
                    changes.add(element)
                    this.selected.add(element)
                    notifySelectedChanged(SimpleSelectionEvent<E>(this, changes))
                }
            } else {
                if (isSelected(element)) {
                    val changes: MutableSet<E> = HashSet()
                    changes.add(element)
                    this.selected.remove(element)
                    notifySelectedChanged(SimpleSelectionEvent<E>(this, changes))
                }
            }
        }
    }

    override fun setSelectedIterableState(elements: Iterable<E>, selected: Boolean): Boolean {
        if (isEnabled) {
            // Found before the selection changes: the elements may be read from it
            val changes: MutableSet<E> = LinkedHashSet()
            for (element in elements) {
                if (element != null && isSelected(element) != selected) changes.add(element)
            }
            if (changes.size > 0) {
                // One by one: a set may go through all that it holds to remove a collection
                if (selected) this.selected.addAll(changes) else for (element in changes) this.selected.remove(element)
                notifySelectedChanged(SimpleSelectionEvent<E>(this, changes))
                return true
            }
        }
        return false
    }

    override fun setSelectedElementsState(selected: Boolean, vararg elements: E): Boolean {
        return setSelectedIterableState(elements.asList(), selected)
    }

    override fun setSelectedElements(vararg elements: E) {
        setSelectedIterable(elements.asList())
    }

    /** Selects exactly the [elements], in their order, each once; null, which is never selected, is left out. */
    override fun setSelectedIterable(elements: Iterable<E>) {
        if (isEnabled) {
            // Gone through once, before the selection changes: they may be given only once, or read from this selection
            val now: MutableSet<E> = LinkedHashSet()
            for (element in elements) {
                if (element != null) now.add(element)
            }
            val changes: MutableSet<E> = HashSet()
            for (element in selected) {
                if (element !in now) changes.add(element)
            }
            for (element in now) {
                if (!isSelected(element)) changes.add(element)
            }
            if (changes.size > 0) {
                selected.clear()
                selected.addAll(now)
                notifySelectedChanged(SimpleSelectionEvent<E>(this, changes))
            }
        }
    }

    override val selectedCount: Int
        get() = selected.size

    override val selectedSet: Set<E>
        get() = selected

    override operator fun iterator(): Iterator<E> {
        return selected.iterator()
    }

    override fun toString(): String {
        var selected = ""
        var first = true
        for (s in this.selected) {
            if (!first) {
                selected += ","
            } else {
                first = false
            }
            selected += s.toString()
        }
        return "SimpleSelection{" +
                "selected=" + selected +
                '}'
    }

    init {
        selected = concurrentLinkedHashSet<E>()
    }
}