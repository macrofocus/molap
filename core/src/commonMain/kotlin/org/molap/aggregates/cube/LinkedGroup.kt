/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube


import org.molap.dataframe.groupKey
import org.molap.platform.Monitor
import org.molap.platform.lock

/**
 * A [Group] that holds its last value and refers to its parent, which keeps its children: groups with a common path
 * share it.
 *
 * @author Luc Girardin
 */
class LinkedGroup : Group {
    override val pathLength: Int
    private val parent: LinkedGroup?
    override val last: Any?
    private var children: MutableMap<Any?, LinkedGroup>? = null

    constructor() {
        pathLength = 0
        parent = null
        last = null
    }

    constructor(parent: LinkedGroup?, value: Any?) {
//        assert(parent != null)
        this.parent = parent
        last = value
        pathLength = parent!!.pathLength + 1
    }

    override fun drillUp(): Group? {
        return parent
    }

    /** The same group for the same value, whichever thread asks for it; for an array, of the same elements ([groupKey]). */
    override fun drillDown(valueAt: Any?): Group = lock(MONITORS[hashCode() and MONITORS.size - 1]) {
        val children = children ?: HashMap<Any?, LinkedGroup>().also { children = it }
        children.getOrPut(groupKey(valueAt)) { LinkedGroup(this, valueAt) }
    }

    override fun getPath(level: Int): Any? {
        var current: LinkedGroup? = this
        for (i in pathLength - 1 downTo level + 1) {
            current = current!!.parent
        }
        return current!!.last
    }

    override val path: Array<Any?>
        get() {
            val path = arrayOfNulls<Any>(pathLength)
            var current: LinkedGroup? = this
            for (i in pathLength - 1 downTo 0) {
                path[i] = current!!.last
                current = current.parent
            }
            return path
        }

    override fun startsWith(group: Group?): Boolean {
        if (this === group) return true
        if (group == null) return false
        val thisPath = path
        val length = thisPath.size
        val otherPath: Array<out Any?> = group.path
        if (otherPath.size >= length) return false
        for (i in otherPath.indices) {
            val o1 = thisPath[i]
            val o2 = otherPath[i]
            if (groupKey(o1) != groupKey(o2)) return false
        }
        return true
    }

    //    @Override
    //    public boolean equals(Object o) {
    //        if (this == o) return true;
    //        if (!(o instanceof Group)) return false;
    //
    //        Group path1 = (Group) o;
    //
    //        return Arrays.equals(getPath(), path1.getPath());
    //    }
    //
    //    @Override
    //    public int hashCode() {
    //        return Arrays.hashCode(getPath());
    //    }
    override fun toString(): String {
        return "LinkedGroup{" +
                "path=" + path.contentToString() +
                '}'
    }

    private companion object {
        /** Those of all the groups, of which there may be millions: each has one of them. */
        val MONITORS = Array(64) { Monitor() }
    }
}
