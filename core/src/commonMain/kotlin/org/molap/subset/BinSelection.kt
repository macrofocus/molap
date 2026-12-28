/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

import org.molap.selection.AbstractMutableSelection
import org.molap.selection.SimpleSelectionEvent

/**
 * The bins chosen by the filter of a binning dimension ([AbstractBinningDimension.filterExact]): a selection that holds
 * null too, the bin of the rows without a value, so that it can be kept or left out as any other category (a
 * SimpleSelection takes null for "clear"). Kept in the order chosen.
 *
 * @author Luc Girardin
 */
internal class BinSelection<E>(private val dataFrame: SubsetDataFrame<*, *, *>) : AbstractMutableSelection<E>() {
    private val selected = LinkedHashSet<E>()

    override val isActive: Boolean
        get() = selected.isNotEmpty() && isEnabled

    override fun isSelected(element: E?): Boolean {
        @Suppress("UNCHECKED_CAST")
        return selected.contains(element as E)
    }

    override val selectedSet: Set<E>
        get() = selected

    override val selectedCount: Int
        get() = selected.size

    /** A copy: the filter may change while its bins are gone through. */
    override fun iterator(): Iterator<E> = selected.toList().iterator()

    override fun clearSelection(): Boolean = dataFrame.noticingErrors {
        if (!isEnabled || selected.isEmpty()) return false
        val changes = LinkedHashSet(selected)
        selected.clear()
        notifySelectedChanged(SimpleSelectionEvent(this, changes))
        return true
    }

    override fun setSelectedElement(element: E) = setSelectedIterable(listOf(element))

    override fun setSelectedState(element: E, selected: Boolean) {
        setSelectedIterableState(listOf(element), selected)
    }

    override fun setSelectedIterableState(elements: Iterable<E>, selected: Boolean): Boolean = dataFrame.noticingErrors {
        if (!isEnabled) return false
        // Found before the selection changes: the elements may be read from it
        val changes = LinkedHashSet<E>()
        for (element in elements) if ((element in this.selected) != selected) changes.add(element)
        if (changes.isEmpty()) return false
        // One by one: a set may go through all that it holds to remove a collection
        if (selected) this.selected.addAll(changes) else for (element in changes) this.selected.remove(element)
        notifySelectedChanged(SimpleSelectionEvent(this, changes))
        return true
    }

    override fun setSelectedElementsState(selected: Boolean, vararg elements: E): Boolean =
        setSelectedIterableState(elements.asList(), selected)

    override fun setSelectedElements(vararg elements: E) = setSelectedIterable(elements.asList())

    override fun setSelectedIterable(elements: Iterable<E>): Unit = dataFrame.noticingErrors {
        if (!isEnabled) return
        val now = LinkedHashSet<E>()
        for (element in elements) now.add(element)
        // Those that leave and those that enter
        val changes = LinkedHashSet<E>()
        for (element in selected) if (element !in now) changes.add(element)
        for (element in now) if (element !in selected) changes.add(element)
        if (changes.isEmpty()) return
        selected.clear()
        selected.addAll(now)
        notifySelectedChanged(SimpleSelectionEvent(this, changes))
    }

    override fun toString(): String = "BinSelection{selected=" + selected.joinToString(",") + "}"
}
