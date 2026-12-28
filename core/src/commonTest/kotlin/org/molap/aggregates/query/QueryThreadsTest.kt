/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.aggregates.aggregation.Aggregation
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cube.InMemoryCube
import org.molap.dataframe.DataFrame
import org.molap.dataframe.IntColumn
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.getCount
import org.molap.dataframe.getMax
import org.molap.dataframe.getSum
import org.molap.dataframe.mapInParallel
import kotlin.test.Test
import kotlin.test.assertEquals

/** Queries read by several threads at once, their dice, and the classes of their columns. */
class QueryThreadsTest {
    private val rows = 2000
    private val df = MutableColumnStoreDataFrame(
        columnStoreOf(
            "a" to dataColumnOf(String::class, List(rows) { "a${it % 7}" }),
            "b" to dataColumnOf(String::class, List(rows) { "b${it % 11}" }),
            "c" to dataColumnOf(String::class, List(rows) { "c${it % 3}" }),
            "units" to IntColumn(IntArray(rows) { 1 }),
        )
    )
    private val sum = df.getSum("units")!!

    @Suppress("UNCHECKED_CAST")
    private fun cube() = InMemoryCube(df as DataFrame<Any?, Any?, Any?>)

    private fun Query.read(): List<List<Any?>> = groups!!.map { group -> (group as Group).path.toList() + aggregations.map { getValue(group, it) } }

    /** Each thread has the groups and the values after the change, whichever is the first to read them. */
    @Test
    fun readAtOnceAfterAChange() {
        val cube = cube()
        val query = cube.query(sum).drillDown("a", "b")
        val queries = listOf(
            query, query.dice(setOf("b1", "b2", "b3")), query.order(sum), query.pivot(sum), query.pivot(sum).pivot(sum),
            cube.query(sum).drillDown("b", "c").pivot(sum).order(sum), cube.query(sum).on(query.cuboid!!, cube.query(sum).drillDown("c").cuboid!!),
        )
        repeat(60) { round ->
            // Another group each time, and another sum
            df.setValueAt(round, "a", "new$round")
            df.setValueAt(round, "units", 2 + round)
            val read = (0 until 28).toList().mapInParallel { queries[it % queries.size].read() }
            val alone = cube()
            val expected = alone.query(sum).drillDown("a", "b").read()
            for (i in read.indices step queries.size) assertEquals(expected, read[i], "round $round, reader $i")
            for (q in queries.indices) for (i in q until read.size step queries.size) assertEquals(queries[q].read(), read[i], "round $round, query $q")
        }
    }

    /**
     * A query over a column that is itself computed in parallel, read inside mapInParallel: a thread that waits for its
     * elements takes those of others, so that two readers waited for each other when the groups were made under a lock.
     */
    @Test
    fun overAColumnComputedInParallel() {
        repeat(20) { round ->
            val cube = InMemoryCube(df.computed())
            val levels = listOf(arrayOf("even"), arrayOf("a", "even"), arrayOf("b", "even"), arrayOf("c", "even"), arrayOf("even", "a"), arrayOf("even", "b"))
            val queries = levels.map { cube.query(sum).drillDown(*it) }
            val read = (0 until 48).toList().mapInParallel { queries[it % queries.size].read() }
            for (i in read.indices) assertEquals(read[i % queries.size], read[i], "round $round, reader $i")
            assertEquals(2, read[0].size)
        }
    }

    /** With a column "even" of which each value is computed by several threads, some of them longer than others. */
    @Suppress("UNCHECKED_CAST")
    private fun DataFrame<*, *, *>.computed(): DataFrame<Any?, Any?, Any?> {
        val source = this as DataFrame<Any?, Any?, Any?>
        return object : DataFrame<Any?, Any?, Any?> by source {
            override fun getValueAt(row: Any?, column: Any?): Any? {
                if (column != "even") return source.getValueAt(row, column)
                val address = source.getRowAddress(row)
                val halves = if (address % 50 != 0) listOf(address % 2, 0) else (0 until 16).toList().mapInParallel { i ->
                    var x = i.toDouble()
                    repeat(if (i % 4 == 0) 4000 else 100) { x = x * 0.5 + 1 }
                    if (i == 0 && x > 0) address % 2 else 0
                }
                return halves.sum()
            }
        }
    }

    /** The first read of the frame of a query, by several threads. */
    @Test
    fun framesReadAtOnce() {
        repeat(60) { round ->
            val frame = cube().query(sum).drillDown("a", "b").pivot(sum).asDataFrame(true)!!
            df.setValueAt(round, "b", "new$round")
            val sizes = (0 until 16).toList().mapInParallel { frame.rowIndex.size to frame.columnIndex.size }
            assertEquals(1, sizes.toSet().size, "$sizes")
            assertEquals(7 to 1 + 11 + round + 1, sizes[0])
        }
    }

    /** No dice (null) keeps every value, also where there was one. */
    @Test
    fun withoutADice() {
        val query = cube().query(sum).drillDown("c")
        assertEquals(query.read(), query.dice(null).read())
        assertEquals(1, query.dice(setOf("c1")).read().size)
        assertEquals(query.read(), query.dice(setOf("c1")).dice(null).read())
        val pivot = cube().query(sum).drillDown("c", "a").pivot(sum)
        assertEquals(pivot.read(), pivot.dice(setOf("c1")).dice(null).read())
    }

    /** The class of a column of the frame is that of its series. */
    @Test
    fun theClassOfAnAggregation() {
        val aggregations: Array<Aggregation<Any?>> = arrayOf(sum, df.getCount("units"), df.getMax("b"))
        @Suppress("UNCHECKED_CAST")
        val frame = cube().query(*aggregations).drillDown("a").asDataFrame(true) as DataFrame<Any?, String, Any?>
        val columns = frame.columns().toList()
        assertEquals(listOf("String", "Double", "Long", "String"), columns.map { frame.getColumn(it)!!.type.simpleName })
        for (column in columns) assertEquals(frame.getColumnClass(column), frame.getColumn(column)!!.type)
    }
}
