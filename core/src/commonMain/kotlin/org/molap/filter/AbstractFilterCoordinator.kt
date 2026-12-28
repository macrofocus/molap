/*
 * Copyright (c) 2018 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.filter


/**
 * Keeps two filters of different elements in sync: what is filtered in one is filtered in the other, by the element
 * that [a2b] and [b2a] give for it (null: none).
 *
 * @author Luc Girardin
 */
abstract class AbstractFilterCoordinator<A, B> constructor(a: MutableFilter<A>, b: MutableFilter<B>) {
    private val a: MutableFilter<A>
    private val b: MutableFilter<B>
    private var updatingFilter: Boolean = false
    /** Passes what changes in the filter of the A on to that of the B. */
    val a2bListener: FilterListener<A> = object : FilterListener<A> {
        override fun filterChanged(event: FilterEvent<A>) {
            if (!updatingFilter) {
                val filtered: Iterable<B> = nonNull(object : Iterable<B?> {
                    public override fun iterator(): Iterator<B?> {
                        return object : Iterator<B?> {
                            var it: Iterator<A> = event.filtered.iterator()
                            public override fun hasNext(): Boolean {
                                return it.hasNext()
                            }

                            public override fun next(): B? {
                                val a: A = it.next()
                                return a2b(a)
                            }
                        }
                    }
                })
                val unfiltered: Iterable<B> = nonNull(object : Iterable<B?> {
                    public override fun iterator(): Iterator<B?> {
                        return object : Iterator<B?> {
                            var it: Iterator<A> = event.unfiltered.iterator()
                            public override fun hasNext(): Boolean {
                                return it.hasNext()
                            }

                            public override fun next(): B? {
                                val a: A = it.next()
                                return a2b(a)
                            }
                        }
                    }
                })
                // Not before the elements are found: one may fail to be
                updatingFilter = true
                try {
                    b.setFilteredState(filtered, unfiltered, a)
                } finally {
                    // Also when a listener fails: the next change is to be followed
                    updatingFilter = false
                }
            }
        }
    }
    /** Passes what changes in the filter of the B on to that of the A. */
    val b2aListener: FilterListener<B> = object : FilterListener<B> {
        override fun filterChanged(event: FilterEvent<B>) {
            if (!updatingFilter) {
                val filtered: Iterable<A> = nonNull(object : Iterable<A?> {
                    public override fun iterator(): Iterator<A?> {
                        return object : Iterator<A?> {
                            var it: Iterator<B> = event.filtered.iterator()
                            public override fun hasNext(): Boolean {
                                return it.hasNext()
                            }

                            public override fun next(): A? {
                                val b: B = it.next()
                                return b2a(b)
                            }
                        }
                    }
                })
                val unfiltered: Iterable<A> = nonNull(object : Iterable<A?> {
                    public override fun iterator(): Iterator<A?> {
                        return object : Iterator<A?> {
                            var it: Iterator<B> = event.unfiltered.iterator()
                            public override fun hasNext(): Boolean {
                                return it.hasNext()
                            }

                            public override fun next(): A? {
                                val b: B = it.next()
                                return b2a(b)
                            }
                        }
                    }
                })
                // Not before the elements are found: one may fail to be
                updatingFilter = true
                try {
                    a.setFilteredState(filtered, unfiltered, b)
                } finally {
                    // Also when a listener fails: the next change is to be followed
                    updatingFilter = false
                }
            }
        }
    }

    /** The element of the other filter that stands for [b], null if none does. */
    abstract fun a2b(b: A): B?
    /** The element of the first filter that stands for [a], null if none does. */
    abstract fun b2a(a: B): A?

    init {
        this.a = a
        this.b = b
        a.addFilterListener(a2bListener)
        b.addFilterListener(b2aListener)
    }

    /**
     * Stops keeping the two in sync: the listeners of this coordinator are removed from both, which then no longer hold
     * it (nor what it refers to).
     */
    open fun dispose() {
        a.removeFilterListener(a2bListener)
        b.removeFilterListener(b2aListener)
    }
}

private fun <T> nonNull(original: Iterable<T?>): Iterable<T> = original.filterNotNull()
