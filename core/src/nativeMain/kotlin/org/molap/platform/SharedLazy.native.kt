/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.platform

import kotlin.concurrent.Volatile

internal actual fun <T> sharedLazy(initializer: () -> T): Lazy<T> = SharedLazy(initializer)

/** A [Lazy] whose threads wait for the one that computes it on a [Monitor], asleep. */
private class SharedLazy<T>(initializer: () -> T) : Lazy<T> {
    /** Null once the value is there, for what it holds to be collected. */
    private var initializer: (() -> T)? = initializer
    private val monitor = Monitor()

    @Volatile
    private var kept: Any? = NotYet

    @Suppress("UNCHECKED_CAST")
    override val value: T
        get() {
            val v = kept
            return if (v !== NotYet) v as T else computed()
        }

    @Suppress("UNCHECKED_CAST")
    private fun computed(): T = lock(monitor) {
        val v = kept
        if (v !== NotYet) v as T else {
            val made = initializer!!()
            kept = made
            initializer = null
            made
        }
    }

    override fun isInitialized(): Boolean = kept !== NotYet

    override fun toString(): String = if (isInitialized()) value.toString() else "Lazy value not initialized yet."
}

private object NotYet
