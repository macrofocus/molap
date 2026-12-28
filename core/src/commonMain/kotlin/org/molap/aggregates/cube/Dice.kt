/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube

import org.molap.dataframe.groupKey

/**
 * The values kept at each level of the dimensions, by a set for each (null: all of them).
 *
 * @author Luc Girardin
 */
class Dice(vararg path: Set<Any?>?) {
    /** The values kept at each level, from the outermost to the innermost; null for all of them. */
    val path: Array<out Set<Any?>?> = path

    /** The values of each level as they are told apart, arrays by their elements ([groupKey]); the set given if it has none. */
    private val keys: Array<Set<Any?>?> = Array(path.size) { i ->
        path[i]?.let { values -> if (values.any { groupKey(it) !== it }) values.mapTo(HashSet()) { groupKey(it) } else values }
    }

    /** The [groupKey]s of the values of the last level, null for all of them. */
    internal val lastKeys: Set<Any?>?
        get() = keys[keys.size - 1]

    /** This dice with more levels below, each with the values that it keeps. */
    fun drillDown(vararg columns: Set<Any?>): Dice {
        val path: Array<Set<Any?>?> = arrayOfNulls<Set<Any?>>(path.size + columns.size)
        this.path.copyInto(path, 0, 0, this.path.size)
        columns.copyInto(path, this.path.size, 0, columns.size)
        return create(*path.requireNoNulls())
    }

    /** This dice with more levels below, each with the values that it keeps, null for all of them. */
    fun drillDownByArray(columns: Array<Set<Any?>?>): Dice {
        val path: Array<Set<Any?>?> = arrayOfNulls<Set<Any?>>(path.size + columns.size)
        this.path.copyInto(path, 0, 0, this.path.size)
        columns.copyInto(path, this.path.size, 0, columns.size)
        return createByArray(path)
    }

    /** This dice without its innermost level, null if it has no level. */
    fun drillUp(): Dice? {
//        assert(path.size > 0) { this }
        return if (path.size > 0) {
            val path: Array<Set<Any?>?> = arrayOfNulls<Set<Any?>>(path.size - 1)
            this.path.copyInto(path, 0, 0, path.size)
            // The levels of the path may be null (all the values of their column)
            createByArray(path)
        } else {
            null
        }
    }

    /** The values kept at the innermost level, null for all of them. */
    val last: Set<Any?>?
        get() = path[path.size - 1]

    /** With the [valuesSets] at the last level, null for all the values of its column. */
    fun changeLast(valuesSets: Set<Any?>?): Dice {
        // the levels before it may be null (all the values of their column): not through drillDown, which wants none
        return drillUp()!!.drillDownByArray(arrayOf(valuesSets))
    }

    override fun equals(o: Any?): Boolean {
        if (this === o) return true
        if (o !is Dice) return false

        // Probably incorrect - comparing Object[] arrays with Arrays.equals
        return keys.contentEquals(o.keys)
    }

    override fun hashCode(): Int {
        return keys.contentHashCode()
    }

    override fun toString(): String {
        return "Dice{" +
                "path=" + path.contentToString() +
                '}'
    }

    companion object {
        private operator fun get(vararg path: Set<Any?>?): Dice {
            return Dice(*path)
        }

        /** The dice that keeps these values at each level. */
        fun create(vararg path: Set<Any?>): Dice {
            return get(*path)
        }

        /** The dice that keeps these values at each level, null for all of them. */
        fun createByArray(path: Array<Set<Any?>?>): Dice {
            return get(*path)
        }
    }
}