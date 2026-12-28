/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.aggregates.cube.Group
import org.molap.aggregates.cube.InMemoryCube
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.IntColumn
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.getSum
import org.molap.subset.SubsetDataFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The groups of one cuboid ([CuboidQuery]). */
class CuboidQueryTest {
    private val sales: ColumnStoreDataFrame<Int, String> = columnStoreOf(
        "shop" to dataColumnOf(String::class, listOf("a", "a", "b", "c")),
        "item" to dataColumnOf(String::class, listOf("x", "y", "x", "y")),
        "units" to IntColumn(intArrayOf(1, 2, 3, 4)),
    )
    private val sum = sales.getSum("units")!!

    @Suppress("UNCHECKED_CAST")
    private fun cube(df: DataFrame<Int, String, *> = sales): Query = InMemoryCube(df as DataFrame<Any?, Any?, Any?>).query(df.getSum("units")!!)

    private fun Query.rows(): List<String> = groups!!.map { group ->
        ((group as Group).path.toList() + getValue(group, aggregations[0]).toString().removeSuffix(".0")).joinToString(" ")
    }

    /** A dice set is on top of what the query is, whatever made it, and replaces only the one set before. */
    @Test
    fun setDice() {
        val items = cube().drillDown("shop", "item")
        val all = listOf("a x 1", "a y 2", "b x 3", "c y 4")
        fun assertDiced(query: Query, ofX: List<String>, ofBoth: List<String>) {
            assertTrue(query.rows().isNotEmpty())
            var told = 0
            query.addQueryListener(object : QueryListener { override fun queryChanged() { told++ } })
            query.setDice(setOf("x"))
            assertEquals(1, told)
            assertEquals(ofX, query.rows())
            query.setDice(setOf("x", "y"))
            assertEquals(ofBoth, query.rows())
        }
        assertDiced(items, listOf("a x 1", "b x 3"), all)
        // the dice that made the query is replaced
        assertDiced(cube().drillDown("shop", "item").dice(setOf("y")), listOf("a x 1", "b x 3"), all)
        assertDiced(cube().drillDown("shop", "item").slice("y"), listOf("a x 1", "b x 3"), all)
        assertDiced(cube().drillDown("shop", "item").collapse(), listOf("a (all) 1", "b (all) 3"), listOf("a (all) 3", "b (all) 3", "c (all) 4"))
        assertDiced(cube().drillDown("shop").dice(setOf("a", "c")).drillDown("item"), listOf("a x 1"), listOf("a x 1", "a y 2", "c y 4"))
        assertDiced(cube().drillDown("item", "shop").drillUp(), listOf("x 4"), listOf("x 4", "y 6"))
        assertDiced(CuboidQuery(cube().drillDown("shop", "item").cuboid, sum), listOf("a x 1", "b x 3"), all)
    }

    /** The queries made before from the one whose dice is set, one after the other, and the change of the data after it. */
    @Test
    fun setDiceUnderOtherQueries() {
        val table = MutableColumnStoreDataFrame(sales)
        val shops = cube(table).drillDown("shop")
        val items = shops.drillDown("item")
        val ordered = items.order(table.getSum("units")!!)
        val ofX = items.slice("x")
        val all = shops.drillUp()
        val ofC = shops.slice("c")
        assertEquals(listOf("a x 1", "a y 2", "b x 3", "c y 4"), items.rows())
        shops.setDice(setOf("a", "b"))
        assertEquals(listOf("a 3", "b 3"), shops.rows())
        assertEquals(listOf("a x 1", "a y 2", "b x 3"), items.rows())
        assertEquals(listOf("a x 1", "a y 2", "b x 3"), ordered.rows())
        assertEquals(listOf("a x 1", "b x 3"), ofX.rows())
        // the level is taken off with its dice, which that of another query replaces
        assertEquals(listOf("10"), all.rows())
        assertEquals(listOf("c 4"), ofC.rows())
        // its own dice, on top of that one
        items.setDice(setOf("y"))
        assertEquals(listOf("a y 2"), ordered.rows())
        table.setValueAt(2, "item", "y")
        table.setValueAt(3, "shop", "a")
        assertEquals(listOf("a 7", "b 3"), shops.rows())
        assertEquals(listOf("b y 3", "a y 6"), ordered.rows())
    }

    /** The queries on a column that the data frame does not have fail at each read, and no other query does. */
    @Test
    fun aColumnThatIsNotThere() {
        val all = cube()
        val shops = all.drillDown("shop")
        for (query in listOf(shops.drillDown("typo"), shops.drillDown("typo").dice(setOf("a")), all.drillDown("typo"))) {
            assertEquals(listOf("a 3", "b 3", "c 4"), shops.rows())
            repeat(2) { assertTrue("typo" in assertFailsWith<RuntimeException> { query.groups }.message!!) }
            assertEquals(listOf("a 3", "b 3", "c 4"), shops.rows())
            assertEquals(listOf("10"), all.rows())
        }
    }

    /** Nor do they give the groups of before when it is taken away; they have groups again once it is back. */
    @Test
    fun aColumnTakenAway() {
        @Suppress("UNCHECKED_CAST")
        val table = SubsetDataFrame(sales as DataFrame<Any?, Any?, Any?>)
        val sum = table.getSum("units")!!
        val shops = InMemoryCube(table).query(sum).drillDown("shop")
        val items = shops.drillDown("item")
        val queries = listOf(items, items.order(sum), items.pivot(sum), shops.on(shops.cuboid!!, items.cuboid!!))
        val rows = queries.map { it.rows() }
        assertEquals(listOf("a x 1", "a y 2", "b x 3", "c y 4"), rows[0])
        @Suppress("UNCHECKED_CAST")
        table.setDataFrame(columnStoreOf(
            "shop" to dataColumnOf(String::class, listOf("a", "d", "d", "e")),
            "units" to IntColumn(intArrayOf(5, 6, 7, 8)),
        ) as DataFrame<Any?, Any?, Any?>)
        for (query in queries) {
            repeat(2) { assertTrue("item" in assertFailsWith<RuntimeException> { query.groups }.message!!) }
        }
        assertEquals(listOf("a 5", "d 13", "e 8"), shops.rows())
        table.setDataFrame(sales)
        assertEquals(rows, queries.map { it.rows() })
        assertEquals(listOf("a 3", "b 3", "c 4"), shops.rows())
    }

    /** Without a level there is nothing to act on, which is told at once. */
    @Test
    fun noLevel() {
        val names = listOf("dice", "slice", "collapse", "drill up", "pivot", "pivot", "dice")
        for (query in listOf(cube(), cube().drillDown("shop").drillUp(), cube().order(sum))) {
            assertEquals(listOf("10"), query.rows())
            listOf<() -> Any?>(
                { query.dice(setOf("a")) }, { query.slice("a") }, { query.collapse() }, { query.drillUp() },
                { query.pivot(sum) }, { query.pivot(sum, arrayOf("a")) }, { query.setDice(setOf("a")) },
            ).forEachIndexed { i, operation ->
                val refused = assertFailsWith<IllegalStateException> { operation() }
                assertTrue("no level to ${names[i]}" in refused.message!!, refused.message)
            }
            // as it was, and still drilled down
            assertEquals(listOf("10"), query.rows())
            assertEquals(listOf("a 3", "b 3", "c 4"), query.drillDown("shop").rows())
        }
    }
}
