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

private external class WeakRef(target: JsAny) {
    fun deref(): JsAny?
}

internal actual class WeakReference<T> actual constructor(referent: T) {
    // A Kotlin object is passed to JS as a JsReference, which is the Wasm GC object itself rather than a wrapper, so the
    // WeakRef targets the referent and not something that could be collected before it.
    private val weak: WeakRef? = if (referent != null) WeakRef((referent as Any).toJsReference()) else null

    @Suppress("UNCHECKED_CAST")
    actual fun get(): T? = weak?.deref()?.unsafeCast<JsReference<Any>>()?.get() as T?
}

internal actual fun orderingClass(value: Any): KClass<*> = value::class
