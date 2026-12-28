/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.platform

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.reflect.KClass

internal actual typealias WeakReference<T> = java.lang.ref.WeakReference<T>

internal actual typealias SoftReference<T> = java.lang.ref.SoftReference<T>

internal actual fun <T> copyOnWriteList(): MutableList<T> = CopyOnWriteArrayList()

internal actual fun <T> concurrentLinkedHashSet(): MutableSet<T> = ConcurrentLinkedHashSet()

internal actual fun <K, V> concurrentMap(): MutableMap<K, V> = ConcurrentHashMap()

internal actual class Monitor

internal actual inline fun <R> lock(monitor: Monitor, action: () -> R): R = synchronized(monitor, action)

internal actual fun <T> sharedLazy(initializer: () -> T): Lazy<T> = lazy(initializer)

internal actual fun orderingClass(value: Any): KClass<*> {
    if (value is Enum<*>) return value.declaringJavaClass.kotlin
    // The highest of its superclasses that is Comparable
    var defining: Class<*> = value.javaClass
    while (true) {
        val above = defining.superclass
        if (above == null || !Comparable::class.java.isAssignableFrom(above)) return defining.kotlin
        defining = above
    }
}
