/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.platform

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Tells one state of the data from the next: another object after each change ([changed]), from any thread.
 *
 * @author Luc Girardin
 */
internal class Changes {
    @Volatile
    var state: Any = Any()
        private set

    fun changed() {
        state = Any()
    }
}

/**
 * What [make] makes of the data, kept until they change ([changes]). Threads that read it at once after a change may each make
 * it, and all have that of the first one done: none waits for another. A lock held while it is made could be waited for by the
 * very threads that it is made with (mapInParallel on native, where a thread that waits takes the work of others). Nothing is
 * kept if it fails, for the next read to fail too, nor if a change is told while it is made.
 *
 * @author Luc Girardin
 */
@OptIn(ExperimentalAtomicApi::class)
internal class Kept<T : Any>(private val changes: Changes, private val make: () -> T) {
    private class Made<T : Any>(val state: Any, val value: T)

    private val made = AtomicReference<Made<T>?>(null)

    val isOutdated: Boolean get() = made.load()?.state !== changes.state

    val value: T
        get() {
            val state = changes.state
            made.load()?.let { if (it.state === state) return it.value }
            val own = Made(state, make())
            while (changes.state === state) {
                val there = made.load()
                if (there != null && there.state === state) return there.value
                if (made.compareAndSet(there, own)) break
            }
            return own.value
        }
}
