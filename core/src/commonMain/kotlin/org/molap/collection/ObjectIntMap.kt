/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.collection

/**
 * A map from objects to integers that gives a value of its own choice, rather than null, for a key it does not have.
 *
 * @author Luc Girardin
 */
class ObjectIntMap<K> {
    private val map: HashMap<K, Int>
    private val noEntryValue: Int

    constructor(initialCapacity: Int, noEntryValue: Int) {
        this.noEntryValue = noEntryValue
        map = HashMap<K, Int>(initialCapacity)
    }

    constructor(map: HashMap<K, Int>, noEntryValue: Int) {
        this.map = map
        this.noEntryValue = noEntryValue
    }

    /** Removes every key. */
    fun clear() {
        map.clear()
    }

    /** Whether the map has the [key]. */
    fun containsKey(key: K): Boolean {
        return map.containsKey(key)
    }

    /** Whether a key has the [value]. */
    fun containsValue(value: Int): Boolean {
        return map.containsValue(value)
    }

    /** The value of the [key], or the no-entry value if the map does not have it. */
    operator fun get(key: K): Int {
        val value: Int? = map.get(key)
        return value ?: noEntryValue
    }

    /** Whether the map has no key. */
    val isEmpty: Boolean
        get() = map.isEmpty()

    /** Gives the [key] the [value]; returns the one that it had, or the no-entry value if there was none. */
    fun put(key: K, value: Int): Int {
        val put: Int? = map.put(key, value)
        return put ?: noEntryValue
    }

    /** Removes the [key], which the map must have; returns its value. */
    fun remove(key: K): Int {
        return map.remove(key)!!
    }

    /** The number of keys. */
    fun size(): Int {
        return map.size
    }

    /**
     * Adds [adjust_amount] to the value of the [key], or gives it [put_amount] if the map does not have it; returns the
     * new value.
     */
    fun adjustOrPutValue(key: K, adjust_amount: Int, put_amount: Int): Int {
        return if (map.containsKey(key)) {
            val value: Int = map.get(key)!!
            val adjustedValue = value + adjust_amount
            map.put(key, adjustedValue)
            adjustedValue
        } else {
            map.put(key, put_amount)
            put_amount
        }
    }

    /** Adds [amount] to the value of the [key]; returns false if the map does not have it. */
    fun adjustValue(key: K, amount: Int): Boolean {
        return if (map.containsKey(key)) {
            val value: Int = map.get(key)!!
            map.put(key, value + amount)
            true
        } else {
            false
        }
    }

    /** A copy of the map without the [keysToRemove]. */
    fun copy(vararg keysToRemove: K): ObjectIntMap<K> {
        val map: ObjectIntMap<K> = ObjectIntMap<K>(HashMap<K, Int>(map), noEntryValue)
        for (k in keysToRemove) {
            map.remove(k)
        }
        return map
    }
}
