/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube

/**
 * A group of rows: the path of the values that its rows share, one for each level of the [Dimensions]; the group with
 * an empty path holds all rows.
 *
 * @author Luc Girardin
 */
public interface Group {
    /** The group one level up, null for the group of all rows. */
    fun drillUp(): Group?
    /** The group below this one whose rows have the value [valueAt] at the next level. */
    fun drillDown(valueAt: Any?): Group
    /** The value of the innermost level. */
    val last: Any?
    /** The values of the group at each level, from the outermost to the innermost: empty for the group of all rows. */
    val path: Array<out Any?>

    /** The value of the group at the level [i], from 0. */
    fun getPath(i: Int): Any?
    /** The number of levels of the group: 0 for the group of all rows. */
    val pathLength: Int

    /** Whether this group is below the other [group]: its path starts with the whole path of that one. */
    fun startsWith(group: Group?): Boolean
}
