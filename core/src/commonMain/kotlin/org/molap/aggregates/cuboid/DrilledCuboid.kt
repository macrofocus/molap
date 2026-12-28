/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cuboid

import org.molap.platform.SoftReference
import org.molap.platform.Kept
import org.molap.aggregates.cube.Cube
import org.molap.aggregates.cube.Dice
import org.molap.aggregates.cube.Dimensions
import org.molap.aggregates.cube.Group
import org.molap.aggregates.query.Structure
import org.molap.aggregates.query.above
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.DistinctValues
import org.molap.dataframe.IntArrayList
import org.molap.dataframe.columnSlice
import org.molap.dataframe.groupKey
import org.molap.dataframe.readValues
import org.molap.series.Series
import kotlin.concurrent.Volatile

/**
 * A child cuboid, in principle ultimately rooted on an `ApexCuboid`.
 *
 * @see org.molap.aggregates.cuboid.ApexCuboid
 * @author Luc Girardin
 */
class DrilledCuboid(cube: Cube, parent: Cuboid, dimensions: Dimensions, dice: Dice, structure: Structure) : AbstractCuboid(cube) {
    private val parent: Cuboid
    override val dimensions: Dimensions
    private val dice: Dice
    private val structure: Structure

    /** What the cuboid keeps of the data; the [rows] of each group made again if the memory was needed for something else. */
    private class Built(val values: Set<Any?>, val parentChildren: Map<Group, MutableSet<Group>>, val groups: Set<Group>, rows: Map<Group, IntArrayList>) {
        @Volatile
        var rows = SoftReference(rows)
    }

    private val built = Kept(changes) { buildAll().first }
    override val values: Set<Any?> get() = built.value.values
    override val groups: Set<Group> get() = built.value.groups

    override fun refresh() {
        built.value
    }

    /**
     * The groups of the cuboid, their values and the rows of each (their addresses in the data frame of the cube), in
     * one pass over the rows of the groups of the parent: the values of the column read at once (a column slice where
     * the data frame gives one), a child group looked up once per distinct value of each parent group rather than once
     * per row. The same groups, in the same order, as computed row by row. The rows without a value are a group too, of
     * the value null, and those with an array of the same elements one group ([groupKey]).
     */
    private fun buildAll(): Pair<Built, Map<Group, IntArrayList>> {
        val values = DistinctValues()
        val parentChildren: MutableMap<Group, MutableSet<Group>> = LinkedHashMap<Group, MutableSet<Group>>()
        // in the order they first appear (under the groups of the parent in theirs), not in that of their hashes
        val groups: MutableSet<Group> = LinkedHashSet<Group>()
        val rows: MutableMap<Group, IntArrayList> = LinkedHashMap<Group, IntArrayList>()
        val dataFrame = cube.dataFrame
        val last: Any? = dimensions.last
        val slice = dataFrame.columnSlice(last)
        // the codes of a column held in a dictionary: the groups looked up by code, no hashing per row
        val dictionary = slice?.column as? DictionaryColumn<*>
        val cells: Array<Any?>? = if (dictionary == null) dataFrame.readValues(last) else null
        val accepted = dice.lastKeys
        // the set not asked itself about null, which it may refuse (Set.of and TreeSet in Java)
        val acceptsNull = accepted == null || accepted.any { it == null }
        val all = structure.last
        for (parentGroup in parent.groups!!) {
            val children: MutableSet<Group> = parentChildren.getOrPut(parentGroup) { LinkedHashSet<Group>() }
            // the rows of the child group of each value met under this parent, or EXCLUDED if the dice leaves it out
            val rowsOf = HashMap<Any?, IntArrayList>()
            val rowsOfCode = if (dictionary != null) arrayOfNulls<IntArrayList>(dictionary.dictionary.size + 1) else null
            fun rowsFor(value: Any?, key: Any? = value): IntArrayList {
                val isAccepted = if (value == null) acceptsNull else accepted == null || accepted.contains(key)
                if (!isAccepted) return EXCLUDED
                val v = if (all) Cuboid.ALL else value
                values.add(v)
                val current = parentGroup.drillDown(v)
                children.add(current)
                groups.add(current)
                return rows.getOrPut(current) { IntArrayList() }
            }
            fun add(address: Int) {
                val list = if (rowsOfCode != null) {
                    val a = slice!!.address(address)
                    val code = if (a < 0) -1 else dictionary!!.codes[a]
                    val slot = if (code < 0) rowsOfCode.size - 1 else code
                    rowsOfCode[slot] ?: rowsFor(if (code < 0) null else dictionary!!.dictionary[code]).also { rowsOfCode[slot] = it }
                } else {
                    val value = cells!![address]
                    val key = groupKey(value)
                    rowsOf[key] ?: rowsFor(value, key).also { rowsOf[key] = it }
                }
                if (list !== EXCLUDED) list.add(address)
            }
            val addresses = (parent as? AbstractCuboid)?.rowAddresses(parentGroup)
            if (addresses != null) {
                for (a in addresses) add(a)
            } else {
                for (row in parent.getRows(parentGroup)!!) add(dataFrame.getRowAddress(row))
            }
        }
        return Built(values.values, parentChildren, groups, rows) to rows
    }

    /** The rows of each group. */
    private fun rows(): Map<Group, IntArrayList> {
        val built = built.value
        return built.rows.get() ?: buildAll().second.also { built.rows = SoftReference(it) }
    }

    /** The addresses of the rows of the [group] in the data frame of the cube. */
    override fun rowAddresses(group: Group?): IntArray? {
        return rows()[group]?.toIntArray() ?: IntArray(0)
    }

    override fun drillDown(vararg columns: Any?): Cuboid? {
        val diceValues: Array<Set<Any?>?> = arrayOfNulls(columns.size)
        val structureValues = BooleanArray(columns.size) { false }
        return cube.getCuboid(dimensions.drillDown(*columns)!!, dice.drillDownByArray(diceValues), structure.drillDown(*structureValues))
    }

    override fun drillUp(): Cuboid? {
        return cube.getCuboid(dimensions.drillUp()!!, dice.drillUp()!!, structure.drillUp()!!)
    }

    override fun slice(value: Any?): Cuboid? {
        return dice(setOf(value))
    }

    override fun dice(valuesSets: Set<Any?>?): Cuboid? {
        return cube.getCuboid(dimensions, dice.changeLast(valuesSets), structure)
    }

    override fun collapse(): Cuboid? {
        return cube.getCuboid(dimensions, dice, structure.changeLast(true))
    }

    /** Whether one of the last [levels] levels has a dice: the cuboid that many levels up then has rows that this one has not. */
    internal fun isDiced(levels: Int): Boolean = (dice.path.size - levels until dice.path.size).any { dice.path[it] != null }

    /**
     * This cuboid with [levels] of its levels collapsed as by [collapse], the last ones or those above the last [kept]:
     * it has the same rows, so gives the totals of the groups above within the dices of these levels. The cube does not
     * know it, as it serves one run of a query: to be made again when the data change.
     */
    internal fun collapsed(levels: Int, kept: Int = 0): DrilledCuboid {
        val collapsed = structure.path.size - kept - levels until structure.path.size - kept
        val parent: Cuboid = when {
            kept > 0 -> (parent as DrilledCuboid).collapsed(levels, kept - 1)
            levels > 1 -> (parent as DrilledCuboid).collapsed(levels - 1)
            else -> parent
        }
        return DrilledCuboid(cube, parent, dimensions, dice, Structure.create(*BooleanArray(structure.path.size) { it in collapsed || structure.path[it] }))
    }

    /** The cuboid of the same rows whose levels are those of this one in another [order], each with its dice, collapsed or not. */
    internal fun reordered(order: List<Int>): Cuboid {
        return cube.getCuboid(
            Dimensions.create(*Array(order.size) { dimensions.path[order[it]] }),
            Dice.createByArray(Array(order.size) { dice.path[order[it]] }),
            Structure.create(*BooleanArray(order.size) { structure.path[order[it]] }),
        )!!
    }

    /** Whether the [level] is collapsed: its groups are then [Cuboid.ALL], whatever the values of the column. */
    internal fun isCollapsed(level: Int): Boolean = structure.path[level]

    /**
     * The cuboid whose levels are those that [change] makes of the ones above the last [levels], then these, with their
     * dices, collapsed or not.
     */
    internal fun changeAbove(levels: Int, change: (Cuboid) -> Cuboid?): Cuboid {
        val above = change(above(levels))!!
        val dice = if (above is DrilledCuboid) above.dice else cube.dice!!
        val structure = if (above is DrilledCuboid) above.structure else cube.structure!!
        val first = dimensions.path.size - levels
        return cube.getCuboid(
            above.dimensions!!.drillDown(*Array(levels) { dimensions.path[first + it] })!!,
            dice.drillDownByArray(Array(levels) { this.dice.path[first + it] }),
            structure.drillDown(*BooleanArray(levels) { this.structure.path[first + it] }),
        )!!
    }

    override fun getGroupsStartingWith(group: Group?): Iterable<Group?>? {
        // none for a group that this level does not have (a value that a parent has no row of)
        return built.value.parentChildren[group] ?: emptySet()
    }

    override fun getGroupsStartingWithCount(group: Group?): Int {
        return built.value.parentChildren[group]?.size ?: 0
    }

    override val groupsCount: Int
        get() = groups.size

   override fun getRows(group: Group?): Iterable<Any?> {
//        if(isDirty()) {
//            build();
//        }
//        if(rows == null) {
//            buildRows();
//        }
        return object : Iterable<Any?> {
            override fun iterator(): Iterator<Any?> {
                val rowsForGroup: IntArrayList? = rows()[group]
                return if (rowsForGroup != null) {
                    object : MutableIterator<Any?> {
                        val dataFrame = cube.dataFrame
                        val size = rowsForGroup.size
                        var i = 0
                        override fun hasNext(): Boolean {
                            return i < size
                        }

                        override fun next(): Any? {
                            return dataFrame.getRowKey(rowsForGroup[i++])
                        }

                        override fun remove() {
                            throw UnsupportedOperationException()
                        }
                    }
                } else {
                    object : MutableIterator<Any?> {
                        override fun hasNext(): Boolean {
                            return false
                        }

                        override fun next(): Any? {
                            return null
                        }

                        override fun remove() {
                            throw UnsupportedOperationException()
                        }
                    }
                }
            }
        }
    }

    private companion object {
        /** The rows of the values the dice leaves out: none added. */
        val EXCLUDED = IntArrayList(0)
    }

    override fun toString(): String {
        return "DrilledCuboid{" +
                "dimensions=" + dimensions +
                '}'
    }

    init {
        this.parent = parent
        this.dimensions = dimensions
        this.dice = dice
        this.structure = structure
    }
}