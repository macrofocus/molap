/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.platform

import kotlin.experimental.ExperimentalNativeApi
import kotlin.reflect.KClass

internal actual class SoftReference<T> actual constructor(private val referent: T) {
    actual fun get(): T? = referent
}

internal actual fun <T> copyOnWriteList(): MutableList<T> = CopyOnWriteList()

internal actual fun <T> concurrentLinkedHashSet(): MutableSet<T> = LockedLinkedHashSet()

internal actual fun <K, V> concurrentMap(): MutableMap<K, V> = LockedMap()

internal actual inline fun <R> lock(monitor: Monitor, action: () -> R): R {
    monitor.enter()
    try {
        return action()
    } finally {
        monitor.exit()
    }
}

@OptIn(ExperimentalNativeApi::class)
internal actual class WeakReference<T> actual constructor(referent: T) {
    private val weak: kotlin.native.ref.WeakReference<Any>? =
        if (referent != null) kotlin.native.ref.WeakReference(referent as Any) else null

    @Suppress("UNCHECKED_CAST")
    actual fun get(): T? = weak?.get() as T?
}

internal actual fun orderingClass(value: Any): KClass<*> = value::class
