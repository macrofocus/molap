/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * The history of live data and its tail as one table: immutable [segments] (Parquet files
 * written before, read when used) followed by the [tail] held in memory, which grows by [append]. The rows are
 * numbered from 0 through the segments then the tail.
 *
 * - [append] adds rows to the tail, announced as [DataFrameEvent.Kind.Appended];
 * - [flush] moves the tail into a new segment (written, typically, to a Parquet file, and read back from it): the rows
 *   and their values stay the same, so nothing is announced;
 * - [dropOldest] removes the oldest segments (a window kept: the files older than a retention), announced as
 *   [DataFrameEvent.Kind.Removed].
 *
 * The segments have the columns of the tail, by the same keys.
 *
 * @param columns the names of the columns, with the class of their values
 * @param history the segments to start from, oldest first
 * @author Luc Girardin
 */
class SegmentedDataFrame<C>(
    private val columns: List<Pair<C, KClass<*>>>,
    history: List<DataFrame<Int, C, Any?>> = emptyList(),
) : AbstractDataFrame<Int, C, Any?>(), Lockable {
    private val parts = ArrayList(history)

    /** The first row of each segment, then the first row of the tail. */
    private var offsets = IntArray(0)

    /** The rows held in memory, after the segments. */
    val tail: AppendableDataFrame<C> = AppendableDataFrame(columns)

    override val columnIndex: UniqueIndex<C> = DefaultUniqueIndex(columns.map { it.first }.toMutableList())

    override var rowIndex: UniqueIndex<Int> = IntegerRangeUniqueIndex(0, -1)
        private set

    /** The segments, oldest first. */
    val segments: List<DataFrame<Int, C, Any?>> get() = parts.toList()

    /** The number of rows in the segments, before the tail. */
    val historyRowCount: Int get() = offsets.lastOrNull() ?: 0

    init {
        index()
        tail.addDataFrameListener(object : DataFrameListener<Int, C> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, C>) {
                index()
                // The rows of the tail are after those of the segments
                val shift = historyRowCount
                notifyDataFrameChanged(
                    DataFrameEvent(event.affectedRows?.map { it + shift }, event.affectedColumns, event.isStructureChanged, event.kind)
                )
            }
        })
    }

    private fun index() {
        val starts = IntArray(parts.size + 1)
        for (i in parts.indices) starts[i + 1] = starts[i] + parts[i].rowCount
        offsets = starts
        rowIndex = IntegerRangeUniqueIndex(0, starts.last() + tail.rowCount - 1)
    }

    override fun getRowClass(row: Int): KClass<*> = Any::class

    override fun getColumnClass(column: C): KClass<*> = columns.first { it.first == column }.second

    override fun getValueAt(row: Int, column: C): Any? {
        val history = historyRowCount
        if (row >= history) return tail.getValueAt(row - history, column)
        // The segment of the row, by binary search on their first rows
        var low = 0
        var high = parts.size - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (offsets[mid] <= row) low = mid else high = mid - 1
        }
        val part = parts[low]
        return part.getValueAt(part.getRowKey(row - offsets[low]), column)
    }

    /** Runs [block] with the rows unchanged meanwhile (appended, moved or dropped): the lock of the tail. */
    override fun <T> locked(block: () -> T): T = tail.locked(block)

    /** Adds [rows] (the values of each in the order of the columns) at the end of the tail, and announces them. */
    fun append(rows: List<List<Any?>>) = tail.append(rows)

    /**
     * Moves the tail into a new segment, [store] writing it (to a Parquet file) and returning the data frame of what it
     * wrote (read back from that file), with the same rows; the tail is then empty. Nothing is announced: the rows and
     * their values stay the same. Nothing done for an empty tail.
     */
    fun flush(store: (DataFrame<Int, C, Any?>) -> DataFrame<Int, C, Any?>) = locked {
        if (tail.rowCount == 0) return@locked
        val part = store(tail)
        require(part.rowCount == tail.rowCount) { "The segment stored has ${part.rowCount} rows for ${tail.rowCount} in the tail" }
        parts += part
        tail.clearSilently()
        index()
    }

    /**
     * Removes the [count] oldest segments (a window kept), announced as [DataFrameEvent.Kind.Removed]; returns them, for
     * their files to be deleted.
     */
    fun dropOldest(count: Int): List<DataFrame<Int, C, Any?>> = locked {
        val n = count.coerceAtMost(parts.size)
        if (n <= 0) return@locked emptyList()
        val removedRows = offsets[n]
        val dropped = parts.subList(0, n).toList()
        parts.subList(0, n).clear()
        index()
        notifyDataFrameChanged(DataFrameEvent((0 until removedRows).toList(), null, true, DataFrameEvent.Kind.Removed))
        dropped
    }
}
