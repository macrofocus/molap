/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggegates

import org.molap.aggregates.aggregation.AbstractAggregation
import org.molap.aggregates.aggregation.AggregateSeriesFunction
import org.molap.aggregates.aggregation.Aggregation
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cuboid.Cuboid
import org.molap.dataframe.AbstractDataFrame
import org.molap.dataframe.ColumnStoreBuilder
import org.molap.dataframe.DataFrame
import org.molap.dataframe.FilterDataFrame
import org.molap.dataframe.IntColumn
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.getCountDistinct
import org.molap.dataframe.getCountDistinctWithNull
import org.molap.dataframe.getDataFrameAggregation
import org.molap.dataframe.getFirst
import org.molap.dataframe.getSum
import org.molap.index.IntegerRangeUniqueIndex
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The cube's groups and sums (read through column slices where the data frame gives them) are those computed naively,
 * from a column store, a filter of it and a data frame read cell by cell, over one and two levels, with a dice.
 */
class CubeTest {
    private val random = Random(5)
    private val n = 2000
    private val cities = listOf("Zurich", "Bern", "Basel", "Geneva")
    private val rows = List(n) {
        Triple(cities[random.nextInt(cities.size)], "k${random.nextInt(7)}", if (random.nextInt(10) == 0) null else random.nextInt(100) / 4.0)
    }

    private fun store(rows: List<Triple<String?, String?, Double?>> = this.rows) = ColumnStoreBuilder("city" to String::class, "kind" to String::class, "value" to Double::class).apply {
        for ((c, k, v) in rows) addRow(c, k, v)
    }.build()

    /** The same values, read cell by cell (no column slice). */
    private fun cellByCell(rows: List<Triple<String?, String?, Double?>> = this.rows): DataFrame<Int, String, Any?> {
        val columns = listOf("city", "kind", "value")
        return object : AbstractDataFrame<Int, String, Any?>() {
            override val rowIndex = IntegerRangeUniqueIndex(0, rows.size - 1)
            override val columnIndex = org.molap.index.DefaultUniqueIndex(columns.toMutableList())
            override fun getRowClass(row: Int) = null
            override fun getColumnClass(column: String) = if (column == "value") Double::class else String::class
            override fun getValueAt(row: Int, column: String): Any? = rows[row].let { if (column == "city") it.first else if (column == "kind") it.second else it.third }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun sums(df: DataFrame<Int, String, Any?>, vararg levels: String, dice: Set<Any?>? = null): Map<List<Any?>, Double?> {
        val view = FilterDataFrame(df) { it % 3 != 0 }
        var agg = view.aggregate(view.getSum("value") as Aggregation<Any?>).drillDown(*levels)
        if (dice != null) agg = agg.dice(dice)
        val result = LinkedHashMap<List<Any?>, Double?>()
        for (g in agg.rows()) result[g!!.path.toList()] = (agg.getValueAt(g, agg.getColumnKey(agg.columnCount - 1)) as Number?)?.toDouble()
        return result
    }

    private fun naive(vararg levels: String, dice: Set<Any?>? = null): Map<List<Any?>, Double?> {
        val result = LinkedHashMap<List<Any?>, Double?>()
        for (i in 0 until n) {
            if (i % 3 == 0) continue
            val (c, k, v) = rows[i]
            val path = levels.map { if (it == "city") c else k }
            if (dice != null && path.last() !in dice) continue
            val sum = result[path]
            result[path] = if (v == null) sum else (sum ?: 0.0) + v
        }
        return result
    }

    private fun assertSame(expected: Map<List<Any?>, Double?>, actual: Map<List<Any?>, Double?>) {
        assertEquals(expected.keys, actual.keys)
        for ((k, v) in expected) assertEquals(v ?: 0.0, actual[k] ?: 0.0, 1e-9, "$k")
    }

    @Test
    fun drillDownAsComputedNaively() {
        for (df in listOf<DataFrame<Int, String, Any?>>(store(), cellByCell())) {
            assertSame(naive("city"), sums(df, "city"))
            assertSame(naive("city", "kind"), sums(df, "city", "kind"))
            assertSame(naive("kind", "city"), sums(df, "kind", "city"))
            assertSame(naive("kind", dice = setOf("k1", "k3")), sums(df, "kind", dice = setOf("k1", "k3")))
            // the last level of several diced (Dice.changeLast failed: the levels before it have no dice)
            assertSame(naive("city", "kind", dice = setOf("k1", "k3")), sums(df, "city", "kind", dice = setOf("k1", "k3")))
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun read(agg: org.molap.aggregates.AggregateDataFrame<*>): Map<List<Any?>, Double?> {
        val result = LinkedHashMap<List<Any?>, Double?>()
        for (g in agg.rows()) result[g!!.path.toList()] = (agg.getValueAt(g, agg.getColumnKey(agg.columnCount - 1)) as Number?)?.toDouble()
        return result
    }

    /** A level read for the first time after a finer one was computed: its sums from those of the finer one (they were null). */
    @Test
    fun coarserLevelsAfterFinerOnes() {
        for (df in listOf<DataFrame<Int, String, Any?>>(store(), cellByCell())) {
            val view = FilterDataFrame(df) { it % 3 != 0 }
            @Suppress("UNCHECKED_CAST")
            val apex = view.aggregate(view.getSum("value") as Aggregation<Any?>)
            val fine = apex.drillDown("city", "kind")
            assertSame(naive("city", "kind"), read(fine))
            val byCity = fine.drillUp()
            assertSame(naive("city"), read(byCity))
            for (v in read(byCity).values) assertTrue(v != null)
            assertSame(naive(), read(apex))
            assertTrue(read(apex).values.single() != null)
        }
    }

    /** A dice keeps some rows of its own level: the levels above still have the totals of all theirs. */
    @Test
    fun coarserLevelsAfterADice() {
        for (df in listOf<DataFrame<Int, String, Any?>>(store(), cellByCell())) {
            val view = FilterDataFrame(df) { it % 3 != 0 }
            val apex = view.aggregate(view.getSum("value")!!, view.getCountDistinct("kind"))
            val diced = apex.drillDown("city", "kind").dice(setOf("k1", "k3"))
            assertEquals(cities.size * 2, diced.rowCount)
            diced.rows().forEach { diced.getValueAt(it, "Sum(value)") }
            val byCity = diced.drillUp()
            for ((path, sum) in naive("city")) {
                val group = byCity.rows().single { it!!.path.toList() == path }
                assertEquals(sum!!, byCity.getValueAt(group, "Sum(value)") as Double, 1e-9)
                assertEquals<Any?>(7, byCity.getValueAt(group, "CountDistinct(kind)"))
            }
        }
    }

    /** The rows without a value have a group of their own, at any level, as those of a value. */
    @Test
    fun missingValuesAreAGroup() {
        val rows = listOf(Triple("Bern", null, 1.0), Triple(null, "k", 2.0), Triple("Bern", "l", 4.0), Triple(null, null, 8.0))
        for (df in listOf<DataFrame<Int, String, Any?>>(store(rows), cellByCell(rows))) {
            val apex = df.aggregate(df.getSum("value")!!)
            assertEquals<Any?>(mapOf(listOf("Bern") to 5.0, listOf(null) to 10.0), read(apex.drillDown("city")))
            val byKind = apex.drillDown("city", "kind")
            assertEquals<Any?>(mapOf(listOf("Bern", null) to 1.0, listOf("Bern", "l") to 4.0, listOf(null, "k") to 2.0, listOf(null, null) to 8.0), read(byKind))
            assertEquals<List<Any?>>(listOf(null, "l", "k", null), byKind.rows().map { byKind.getValueAt(it, "kind") })
            assertEquals<Any?>(mapOf(listOf("Bern", null) to 1.0, listOf(null, null) to 8.0), read(byKind.slice(null)))
            // as a counted value, from the rows or from a finer level
            val kinds = df.aggregate(df.getCountDistinct("kind"), df.getCountDistinctWithNull("kind"))
            for (byCity in listOf(kinds.drillDown("city"), kinds.drillDown("city", "value").also { fine -> fine.rows().forEach { fine.getValueAt(it, "CountDistinct(kind)") } }.drillUp())) {
                assertEquals<List<Any?>>(listOf(1, 1), byCity.rows().map { byCity.getValueAt(it, "CountDistinct(kind)") })
                assertEquals<List<Any?>>(listOf(2, 2), byCity.rows().map { byCity.getValueAt(it, "CountDistinctWithNull(kind)") })
            }
            // as a column of a pivot, the last one
            val pivot = byKind.pivot(df.getSum("value")!!)
            assertEquals(listOf<String?>("city", "k", "l", "null"), pivot.columns().toList())
            assertEquals<List<Any?>>(listOf(1.0, 8.0), pivot.rows().map { pivot.getValueAt(it, "null") })
        }
    }

    /** The value of the first row of each group (null if it has none), read from the rows or from a finer level. */
    @Test
    fun firstValues() {
        val df = columnStoreOf(
            "city" to dataColumnOf(String::class, listOf("Bern", "Basel", "Bern", "Basel", "Bern")),
            "kind" to dataColumnOf(String::class, listOf("k", "k", "l", "l", "k")),
            "value" to dataColumnOf(Int::class, listOf(5, null, 3, 2, 1)),
        )
        val first = df.aggregate(df.getFirst("value"))
        val byKind = first.drillDown("city", "kind")
        assertEquals<List<Any?>>(listOf(5, 3, null, 2), byKind.rows().map { byKind.getValueAt(it, "First(value)") })
        for (byCity in listOf(first.drillDown("city"), byKind.drillUp())) {
            assertEquals<List<Any?>>(listOf(5, null), byCity.rows().map { byCity.getValueAt(it, "First(value)") })
        }
    }

    /** A function that gives no value for a group is asked once for it. */
    @Test
    fun aggregatesWithoutAValue() {
        val df = columnStoreOf("city" to dataColumnOf(String::class, listOf("Bern", "Basel", "Bern")), "value" to IntColumn(intArrayOf(1, 2, 3)))
        val groups = ArrayList<List<Any?>>()
        val several = object : AggregateSeriesFunction<Int?> {
            override fun aggregate(cuboid: Cuboid, rows: Iterable<Any?>?): Int? = rows!!.toList().also { groups.add(it) }.size.takeIf { it > 1 }
        }
        val aggregation = object : AbstractAggregation<Any?>() {
            override val type = Int::class
            override val name = "several"
            override fun compute(cuboid: Cuboid?, group: Group?): Any? = cuboid!!.getAggregate(group, several)
        }
        val byCity = df.aggregate(aggregation).drillDown("city")
        repeat(2) { assertEquals<List<Any?>>(listOf(2, null), byCity.rows().map { byCity.getValueAt(it, "several") }) }
        assertEquals(listOf(listOf<Any?>(0, 2), listOf<Any?>(1)), groups)
    }

    /** The rows of each group as a data frame. */
    @Test
    fun dataFramesOfTheGroups() {
        val df = columnStoreOf("city" to dataColumnOf(String::class, listOf("Bern", "Basel", "Bern")), "value" to IntColumn(intArrayOf(1, 2, 3)))
        @Suppress("UNCHECKED_CAST")
        val byCity = df.aggregate(df.getDataFrameAggregation() as Aggregation<Any?>).drillDown("city")
        val frames = byCity.rows().map { byCity.getValueAt(it, "DataFrame") as DataFrame<Any?, Any?, Any?> }
        assertEquals(listOf(listOf<Any?>(0, 2), listOf<Any?>(1)), frames.map { it.rows().toList() })
        assertEquals(listOf(listOf<Any?>(1, 3), listOf<Any?>(2)), frames.map { frame -> frame.rows().map { frame.getValueAt(it, "value") } })
        assertEquals(listOf(2, 1), frames.map { it.rowCount })
    }

    /** The groups in the order they first appear (under their parent, in its order), not in that of their hashes. */
    @Test
    fun groupsInOrderOfAppearance() {
        for (df in listOf<DataFrame<Int, String, Any?>>(store(), cellByCell())) {
            assertEquals(naive("city").keys.toList(), sums(df, "city").keys.toList())
            val parents = naive("city").keys.map { it[0] }
            val expected = naive("city", "kind").keys.sortedBy { parents.indexOf(it[0]) }
            assertEquals(expected, sums(df, "city", "kind").keys.toList())
        }
    }
}
