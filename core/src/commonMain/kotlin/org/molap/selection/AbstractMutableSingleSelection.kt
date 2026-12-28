/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.selection

import org.molap.platform.copyOnWriteList
import org.molap.platform.WeakReference
import org.molap.platform.tellAll

/**
 * What the implementations of [MutableSingleSelection] have in common.
 *
 * @author Luc Girardin
 */
abstract class AbstractMutableSingleSelection<E>() : AbstractMutableSelection<E>(), MutableSingleSelection<E> {
    private val listeners: MutableList<SingleSelectionListener<E>> = copyOnWriteList<SingleSelectionListener<E>>()
    override fun addSingleSelectionListener(listener: SingleSelectionListener<E>) {
        listeners.add(listener)
    }

    override fun addWeakSingleSelectionListener(listener: SingleSelectionListener<E>) {
        val weakListener = WeakSingleSelectionListener(listener)
        listeners.add(weakListener)
    }

    override fun removeSingleSelectionListener(listener: SingleSelectionListener<E>) {
        if (listener is WeakSingleSelectionListener) {
            val removed = listeners.remove(listener)
        } else {
            var toRemove: SingleSelectionListener<E>? = null
            for (selectionListener in listeners) {
                var comparable: SingleSelectionListener<E>?
                comparable = if (selectionListener is WeakSingleSelectionListener) {
                    selectionListener.getReference()
                } else {
                    selectionListener
                }
                if (listener.equals(comparable)) {
                    toRemove = selectionListener
                }
            }
            if (toRemove != null) {
                val removed = listeners.remove(toRemove)
            }
        }
    }

    /**
     * Tells the listeners, those of a single selection and then those of any selection, that the element selected
     * changed.
     */
    protected fun notifySingleSelectedChanged(event: SingleSelectionEvent<E>) {
        // As one list, those of single selections first
        listOf({ listeners.tellAll { it.selectionChanged(event) } }, { super.notifySelectedChanged(event) }).tellAll { it() }
    }

    private inner class WeakSingleSelectionListener(listener: SingleSelectionListener<E>) : SingleSelectionListener<E> {
        private val l_ref: WeakReference<SingleSelectionListener<E>>
        override fun selectionChanged(event: SingleSelectionEvent<E>) {
            val l: SingleSelectionListener<E>? = getReference()
            if (l != null) {
                l.selectionChanged(event)
            } else {
                removeSingleSelectionListener(this)
            }
        }

        fun getReference(): SingleSelectionListener<E>? {
            return l_ref.get()
        }

        override fun toString(): String {
            val l: SingleSelectionListener<E>? = getReference()
            return if (l != null) {
                "Weak[$l]"
            } else {
                this::class.toString() + "@" + hashCode()
            }
        }

        init {
            l_ref = WeakReference<SingleSelectionListener<E>>(listener)
        }
    }
}