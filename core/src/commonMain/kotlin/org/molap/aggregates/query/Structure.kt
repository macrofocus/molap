/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query


/**
 * A path of booleans, one per level, drilled down and up as a [Group] is.
 *
 * @author Luc Girardin
 */
class Structure protected constructor(vararg path: Boolean) {
    /** Whether each level is collapsed, from the outermost to the innermost. */
    val path: BooleanArray
    /** This structure without its innermost level, null if it has no level. */
    fun drillUp(): Structure? {
        return if (path.size > 0) {
            getDrillUp(*path)
        } else {
            null
        }
    }

    /** This structure with more levels below. */
    fun drillDown(vararg columns: Boolean): Structure {
        val path = BooleanArray(path.size + columns.size)
        this.path.copyInto(path, 0, 0, this.path.size)
        columns.copyInto(path, this.path.size, 0, columns.size)
        return create(*path)
    }

    /** This structure with one more level below. */
    fun drillDown(valueAt: Boolean): Structure {
        return getDrillDown(valueAt, *path)
    }

    /** Whether the innermost level is collapsed. */
    val last: Boolean
        get() = path[path.size - 1]

    /** This structure with the innermost level collapsed or not. */
    fun changeLast(value: Boolean): Structure {
        return drillUp()!!.drillDown(value)
    }

    override fun equals(o: Any?): Boolean {
        if (this === o) return true
        if (o !is Structure) return false

        // Probably incorrect - comparing Boolean[] arrays with Arrays.equals
        return path.contentEquals(o.path)
    }

    override fun hashCode(): Int {
        return path.contentHashCode()
    }

    override fun toString(): String {
        return "Structure{" +
                "path=" + path.contentToString() +
                '}'
    }

    /** Whether this structure is below the other [structure]: its path starts with the whole path of that one. */
    fun startsWith(structure: Structure?): Boolean {
        if (this === structure) return true
        if (structure == null) return false
        val length = path.size
        if (structure.path.size >= length) return false
        for (i in structure.path.indices) {
            val o1 = path[i]
            val o2 = structure.path[i]
            if (o1 != o2) return false
        }
        return true
    }

    companion object {
        private operator fun get(vararg path: Boolean): Structure {
            return Structure(*path)
        }

        private fun getDrillDown(last: Boolean, vararg path: Boolean): Structure {
            val newPath = BooleanArray(path.size + 1)
            path.copyInto(newPath, 0, 0, path.size)
            newPath[newPath.size - 1] = last
            return get(*newPath)
        }

        private fun getDrillUp(vararg path: Boolean): Structure {
            val newPath = BooleanArray(path.size - 1)
            path.copyInto(newPath, 0, 0, newPath.size)
            return get(*newPath)
        }

        /** The structure without any level. */
        fun createRoot(): Structure {
            return get()
        }

        /** The structure with these levels, from the outermost to the innermost. */
        fun create(vararg path: Boolean): Structure {
            return get(*path)
        }
    }

    init {
        this.path = path
    }
}