/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.platform

import kotlin.reflect.KClass

internal actual class SoftReference<T> actual constructor(private val referent: T) {
    actual fun get(): T? = referent
}

internal actual fun <T> copyOnWriteList(): MutableList<T> = CopyOnWriteList()

// One thread: no lock needed
internal actual fun <T> concurrentLinkedHashSet(): MutableSet<T> = LinkedHashSet()

internal actual fun <K, V> concurrentMap(): MutableMap<K, V> = HashMap()

internal actual class Monitor

internal actual inline fun <R> lock(monitor: Monitor, action: () -> R): R = action()

internal actual fun <T> sharedLazy(initializer: () -> T): Lazy<T> = lazy(initializer)

internal actual typealias JsExportClass = kotlin.js.JsExport

private external class WeakRef(target: Any) {
    fun deref(): Any?
}

internal actual class WeakReference<T> actual constructor(referent: T) {
    // WeakRef only takes objects (functions included); anything else (null, strings, numbers, booleans) is held strongly,
    // as such values have no identity to be collected anyway.
    private val weak: WeakRef? = if (canBeHeldWeakly(referent)) WeakRef(referent!!) else null
    private val strong: T? = if (weak == null) referent else null

    @Suppress("UNCHECKED_CAST")
    actual fun get(): T? = if (weak != null) weak.deref() as T? else strong
}

private fun canBeHeldWeakly(value: Any?): Boolean {
    if (value == null) return false
    val type = jsTypeOf(value)
    return type == "object" || type == "function"
}

internal actual fun orderingClass(value: Any): KClass<*> = value::class
