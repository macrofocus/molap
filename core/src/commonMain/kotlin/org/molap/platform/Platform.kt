/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.platform

import kotlin.reflect.KClass

// What MOLAP needs of each platform: references
// for listeners and caches, the collections its listeners and caches are kept in, a lock, and the export of classes to
// JavaScript. Internal: not part of MOLAP's API.

/**
 * A reference that does not keep [referent] from being collected (on the JVM, java.lang.ref.WeakReference).
 *
 * @author Luc Girardin
 */
internal expect class WeakReference<T>(referent: T) {
    fun get(): T?
}

/**
 * A reference that the JVM may clear when memory runs low (java.lang.ref.SoftReference); elsewhere a plain reference,
 * as JS, Wasm and native have nothing to clear it by.
 *
 * @author Luc Girardin
 */
internal expect class SoftReference<T>(referent: T) {
    fun get(): T?
}

/**
 * A list whose iterators walk a snapshot (java.util.concurrent.CopyOnWriteArrayList on the JVM, [CopyOnWriteList]
 * elsewhere): a listener may add or remove listeners while they are notified.
 */
internal expect fun <T> copyOnWriteList(): MutableList<T>

/**
 * A map safe to share between threads (a ConcurrentHashMap on the JVM, one with a lock on native; a HashMap where there is one
 * thread), also while it is gone through: without null keys or values, and changed by its own functions only, not through its
 * keys, values or entries.
 */
internal expect fun <K, V> concurrentMap(): MutableMap<K, V>

/** A set safe for concurrent use that keeps the order of insertion, its iterators going through a snapshot of it. */
internal expect fun <T> concurrentLinkedHashSet(): MutableSet<T>

/**
 * The class that defines the natural order of [value], a Comparable: where the platform tells it, that of the Dates for a
 * Timestamp, and that of the enum for a constant with a body of its own; else its own.
 */
internal expect fun orderingClass(value: Any): KClass<*>

/**
 * What a thread holds while others wait ([lock]): it may take one that it holds again.
 *
 * @author Luc Girardin
 */
internal expect class Monitor()

/** [action] holding the [monitor], on the JVM and native; elsewhere, with one thread, [action] alone. */
internal expect inline fun <R> lock(monitor: Monitor, action: () -> R): R

/**
 * A value computed when first asked for, by one thread, then kept: Kotlin's `lazy`, but on native with a [Monitor]. The lock of
 * Kotlin/Native's own (2.5.0) knows its owner by a hash of 32 bits: of many threads two may have the same, and the lock then
 * stays taken for ever, those that wait for it spinning. To use for every value that several threads may ask for.
 */
internal expect fun <T> sharedLazy(initializer: () -> T): Lazy<T>

/**
 * Exports the annotated class to JavaScript on the Kotlin/JS target; nothing elsewhere (Kotlin/Wasm exports top-level
 * functions only).
 *
 * @author Luc Girardin
 */
@OptIn(ExperimentalMultiplatform::class)
@OptionalExpectation
@Target(AnnotationTarget.CLASS)
internal expect annotation class JsExportClass()
