/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.platform.Monitor
import org.molap.platform.lock
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * A data frame that grows by rows added at the end (live data: the points arriving from sensors, meters, markets), and
 * loses its oldest rows at the start (a window kept: [removeFirst], [removeWhile]), its rows numbered from 0. Each change
 * is announced as [DataFrameEvent.Kind.Appended] or [DataFrameEvent.Kind.Removed] with the rows concerned, so that the
 * listeners able to can update what they derive instead of computing it again. On the JVM, rows can be appended on one
 * thread (a producer) while they are read on another (the user interface).
 *
 * @param columns the names of the columns, with the class of their values
 * @author Luc Girardin
 */
class AppendableDataFrame<C>(columns: List<Pair<C, KClass<*>>>) : AbstractDataFrame<Int, C, Any?>(), Lockable {
    /** Held to read or change the rows. */
    private val monitor = Monitor()
    private val names: List<C> = columns.map { it.first }
    private val classes: Map<C, KClass<*>> = columns.toMap()
    private val values: Map<C, ArrayList<Any?>> = names.associateWith { ArrayList() }

    override val columnIndex: UniqueIndex<C> = DefaultUniqueIndex(names.toMutableList())

    override var rowIndex: UniqueIndex<Int> = IntegerRangeUniqueIndex(0, -1)
        private set

    override fun getRowClass(row: Int): KClass<*> = Any::class

    override fun getColumnClass(column: C): KClass<*> = classes.getValue(column)

    /** Runs [block] with the rows unchanged meanwhile: the same lock as [append] and [removeFirst]. */
    override fun <T> locked(block: () -> T): T = lock(monitor) { block() }

    override fun getValueAt(row: Int, column: C): Any? = lock(monitor) { values.getValue(column)[row] }

    /** Removes the first [count] rows (the oldest), and announces them; the others are then numbered from 0. */
    fun removeFirst(count: Int): Unit = lock(monitor) {
        val n = count.coerceAtMost(rowCount)
        if (n <= 0) return
        for (c in names) values.getValue(c).subList(0, n).clear()
        rowIndex = IntegerRangeUniqueIndex(0, rowCount - n - 1)
        notifyDataFrameChanged(DataFrameEvent((0 until n).toList(), null, true, DataFrameEvent.Kind.Removed))
    }

    /**
     * Removes the first rows while [old] says so of them (the rows older than a window kept: `{ time(it) < now - 24 h }`),
     * the row numbers given to [old] those before the removal.
     */
    fun removeWhile(old: (row: Int) -> Boolean) {
        var n = 0
        while (n < rowCount && old(n)) n++
        removeFirst(n)
    }

    /** Removes all the rows without announcing it: for a [SegmentedDataFrame], whose rows stay the same, moved to history. */
    internal fun clearSilently(): Unit = lock(monitor) {
        for (c in names) values.getValue(c).clear()
        rowIndex = IntegerRangeUniqueIndex(0, -1)
    }

    /** Adds [rows] (the values of each in the order of the columns) at the end, and announces them. */
    fun append(rows: List<List<Any?>>): Unit = lock(monitor) {
        if (rows.isEmpty()) return
        val first = rowCount
        for (row in rows) {
            require(row.size == names.size) { "A row of ${row.size} values for ${names.size} columns" }
            for ((i, c) in names.withIndex()) values.getValue(c).add(row[i])
        }
        rowIndex = IntegerRangeUniqueIndex(0, first + rows.size - 1)
        notifyDataFrameChanged(DataFrameEvent((first until first + rows.size).toList(), null, true, DataFrameEvent.Kind.Appended))
    }
}
