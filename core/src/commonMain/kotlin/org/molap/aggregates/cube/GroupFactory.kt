/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube

/**
 * Creates the [Group]s: the root, which holds all rows, and those at a path below it.
 *
 * @author Luc Girardin
 */
object GroupFactory {
    /** The group of all rows. */
    fun createRoot(): Group {
        return if (false) {
            ArrayGroup.get()
        } else {
            LinkedGroup()
        }
    }

    /** The group with this [path], from the outermost level to the innermost. */
    fun create(vararg path: Any?): Group {
        return if (false) {
            ArrayGroup.get(path)
        } else {
            create(createRoot(), *path)
        }
    }

    /** The group with this [path] below the group [root]. */
    fun create(root: Group, vararg path: Any?): Group {
        var current: Group = root
        for (o in path) {
            current = current.drillDown(o)
        }
        return current
    }
}