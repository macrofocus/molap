/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalAtomicApi::class)

package org.molap.platform

import org.molap.dataframe.PoolCondition
import org.molap.dataframe.PoolLock
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.native.concurrent.ThreadLocal

/**
 * A lock of an object, which its thread may take again: free, it is taken by one compareAndSet; the threads that wait for any
 * of them sleep on one condition. Nothing of the system to release, as there may be one for each set or cuboid.
 */
internal actual class Monitor actual constructor() {
    private val owner = AtomicReference<Any?>(null)

    /** How many times the owner has taken it: read and written by it only. */
    private var depth = 0

    fun enter() {
        val me: Any = ThisThread
        if (owner.load() !== me && !owner.compareAndSet(null, me)) Waiting.until { owner.compareAndSet(null, me) }
        depth++
    }

    fun exit() {
        if (--depth > 0) return
        owner.store(null)
        Waiting.wake()
    }
}

/** An object of each thread. */
@ThreadLocal
private object ThisThread

/** The threads that wait for a [Monitor]. */
private object Waiting {
    private val lock = PoolLock()
    private val released = PoolCondition()
    private val count = AtomicInt(0)

    /** Waits until [take] succeeds, tried again each time that a monitor is released. */
    inline fun until(take: () -> Boolean) {
        lock.lock()
        // Before it is tried: who releases it after sees that a thread waits
        count.incrementAndFetch()
        while (!take()) released.await(lock)
        count.decrementAndFetch()
        lock.unlock()
    }

    fun wake() {
        if (count.load() == 0) return
        lock.lock()
        released.broadcast()
        lock.unlock()
    }
}
