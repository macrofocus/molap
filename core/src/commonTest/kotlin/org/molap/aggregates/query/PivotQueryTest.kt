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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The last level of a query as columns ([Query.pivot]), and the queries made from it. */
class PivotQueryTest {
    private val sales: ColumnStoreDataFrame<Int, String> = columnStoreOf(
        "region" to dataColumnOf(String::class, listOf("n", "n", "n", "s", "s", "s")),
        "shop" to dataColumnOf(String::class, listOf("a", "a", "b", "c", "c", "d")),
        "item" to dataColumnOf(String::class, listOf("x", "y", "x", "x", "y", "y")),
        "units" to IntColumn(intArrayOf(1, 2, 3, 4, 5, 6)),
    )
    private val sum = sales.getSum("units")!!

    private fun query(df: DataFrame<Int, String, *> = sales): Query = InMemoryCube(df.untyped()).query(df.getSum("units")!!)
    private fun shops(df: DataFrame<Int, String, *> = sales): Query = query(df).drillDown("region", "shop", "item").pivot(df.getSum("units")!!)

    /** The columns, then each row: its path and its values, - for a missing one. */
    private fun Query.table(): List<String> = listOf(aggregations.joinToString(" ") { it.name!! }) + groups!!.map { group ->
        ((group as Group).path.toList() + aggregations.map { getValue(group, it)?.toString()?.removeSuffix(".0") ?: "-" }).joinToString(" ")
    }

    private val all = listOf("x y", "n a 1 2", "n b 3 -", "s c 4 5", "s d - 6")

    /** An item that a shop does not have, once the items were drilled down further by another query. */
    @Test
    fun missingItemsOfALevelDrilledDownElsewhere() {
        val df = columnStoreOf(
            "shop" to dataColumnOf(String::class, listOf("a", "b", "b")),
            "item" to dataColumnOf(String::class, listOf("x", "x", "y")),
            "kind" to dataColumnOf(String::class, listOf("k", "k", "l")),
            "units" to IntColumn(intArrayOf(1, 2, 3)),
        )
        val items = query(df).drillDown("shop", "item")
        assertEquals(3, items.drillDown("kind").groups!!.size)
        assertEquals(listOf("x y", "a 1 -", "b 2 3"), items.pivot(df.getSum("units")!!).table())
    }

    /** The column of the items without a value beside that of an item called null, which would hide it in a data frame. */
    @Test
    fun aMissingItemAndOneCalledNull() {
        val df = columnStoreOf(
            "shop" to dataColumnOf(String::class, listOf("a", "b", "b", "b")),
            "item" to dataColumnOf(String::class, listOf("x", "null", null, "null (2)")),
            "units" to IntColumn(intArrayOf(1, 2, 3, 4)),
        )
        val sum = df.getSum("units")!!
        val pivot = df.aggregate(sum).drillDown("shop", "item").pivot(sum)
        assertEquals(listOf<String?>("shop", "null", "null (2)", "x", "null (3)"), pivot.columns().toList())
        assertEquals(listOf<Any?>("b", 2.0, 4.0, null, 3.0), pivot.columns().map { pivot.getValueAt(pivot.getRowKey(1), it) })
        // only then
        val some = df.aggregate(sum).drillDown("shop", "item").dice(setOf("x", null)).pivot(sum)
        assertEquals(listOf<String?>("shop", "x", "null"), some.columns().toList())
    }

    /** An item with the name of a level, which would hide it in a data frame: both are there, the level under its name. */
    @Test
    fun anItemWithTheNameOfALevel() {
        fun pivot(items: List<String?>, vararg levels: String, includeIndex: Boolean = true): DataFrame<*, *, *> {
            val df = columnStoreOf(
                "region" to dataColumnOf(String::class, List(items.size) { "n" }),
                "shop" to dataColumnOf(String::class, List(items.size) { if (it == 0) "a" else "b" }),
                "item" to dataColumnOf(String::class, items),
                "units" to IntColumn(IntArray(items.size) { it + 1 }),
            )
            return df.aggregate(includeIndex, df.getSum("units")!!).drillDown(*levels, "item").pivot(df.getSum("units")!!)
        }
        fun assertTable(pivot: DataFrame<*, *, *>, vararg expected: List<Any?>) {
            val df = pivot.untyped()
            assertEquals<List<Any?>>(expected[0], df.columns().toList())
            assertEquals<List<Any?>>(expected[0], List(df.columnCount) { df.getColumnKey(it) })
            assertEquals(List(df.columnCount) { it }, expected[0].map { df.getColumnAddress(it) })
            val rows = expected.drop(1)
            assertEquals(rows, df.rows().map { row -> df.columns().map { df.getValueAt(row, it) } })
            assertEquals(rows, df.rows().map { row -> df.columns().map { df.getColumn(it)!!.get(row) } })
        }
        assertTable(pivot(listOf("shop", "x"), "shop"), listOf("shop", "shop (2)", "x"), listOf("a", 1.0, null), listOf("b", null, 2.0))
        // the numbered name is that of an item too
        assertTable(pivot(listOf("shop (2)", "shop"), "shop"), listOf("shop", "shop (3)", "shop (2)"), listOf("a", null, 1.0), listOf("b", 2.0, null))
        assertTable(
            pivot(listOf("shop", "region", null, "null"), "region", "shop"),
            listOf("region", "shop", "null", "region (2)", "shop (2)", "null (2)"),
            listOf("n", "a", null, null, 1.0, null), listOf("n", "b", 4.0, 2.0, null, 3.0),
        )
        // no level among the columns
        assertTable(pivot(listOf("shop", "x"), "shop", includeIndex = false), listOf("shop", "x"), listOf(1.0, null), listOf(null, 2.0))
    }

    /** The names are those of the items after a change of the data. */
    @Test
    fun anItemThatTakesTheNameOfALevel() {
        val table = MutableColumnStoreDataFrame(sales)
        val pivot = table.aggregate(table.getSum("units")!!).drillDown("shop", "item").pivot(table.getSum("units")!!)
        assertEquals(listOf<String?>("shop", "x", "y"), pivot.columns().toList())
        table.setValueAt(5, "item", "shop")
        assertEquals(listOf<String?>("shop", "shop (2)", "x", "y"), pivot.columns().toList())
        assertEquals("shop (2)", pivot.getColumnKey(1))
        assertEquals<List<Any?>>(listOf("d", 6.0, null, null), pivot.columns().map { pivot.getValueAt(pivot.getRowKey(3), it) })
    }

    @Test
    fun diced() {
        assertEquals(all, shops().table())
        assertEquals(listOf("x y", "n a 1 2", "s c 4 5"), shops().dice(setOf("a", "c")).table())
        // the columns of the rows left
        assertEquals(listOf("x", "n b 3"), shops().slice("b").table())
        // the dice of the columns stays
        val ofY = query().drillDown("region", "shop", "item").dice(setOf("y")).pivot(sum)
        assertEquals(listOf("y", "n a 2", "n b -", "s c 5"), ofY.dice(setOf("a", "b", "c")).table())
        // given columns stay those given
        val given = query().drillDown("region", "shop", "item").pivot(sum, arrayOf("y", "x"))!!
        assertEquals(listOf("y x", "n b - 3"), given.slice("b").table())
    }

    @Test
    fun collapsed() {
        assertEquals(listOf("x y", "n (all) 4 2", "s (all) 4 11"), shops().collapse().table())
    }

    @Test
    fun drilledUp() {
        assertEquals(listOf("x y", "n 4 2", "s 4 11"), shops().drillUp().table())
        assertEquals(listOf("x y", "8 13"), shops().drillUp().drillUp().table())
    }

    @Test
    fun drilledDown() {
        val regions = query().drillDown("region", "item").pivot(sum)
        assertEquals(all, regions.drillDown("shop").table())
        assertEquals(all, query().drillDown("item").pivot(sum).drillDown("region", "shop").table())
        assertEquals(listOf("region", "shop"), regions.drillDown("shop").dimensions!!.path.toList())
    }

    /** One after the other, and from the ordered rows of a pivot. */
    @Test
    fun derivedAgain() {
        assertEquals(listOf("x", "n b 3"), shops().dice(setOf("b", "c")).drillUp().slice("n").drillDown("shop").slice("b").table())
        assertEquals(listOf("x y", "n a 1 2", "s c 4 5"), shops().order(sum).dice(setOf("a", "c")).table())
    }

    @Test
    fun followsTheData() {
        val table = MutableColumnStoreDataFrame(sales)
        val pivot = shops(table).dice(setOf("a", "c"))
        assertEquals(listOf("x y", "n a 1 2", "s c 4 5"), pivot.table())
        table.setValueAt(5, "shop", "a")
        assertEquals(listOf("x y", "n a 1 2", "s c 4 5", "s a - 6"), pivot.table())
    }

    /** The rows diced in place, those of the queries made from the pivot too. */
    @Test
    fun setDice() {
        val pivot = shops()
        val collapsed = pivot.collapse()
        val ordered = pivot.order(sum)
        assertEquals(all, pivot.table())
        assertEquals(listOf("x y", "n (all) 4 2", "s (all) 4 11"), collapsed.table())
        var told = 0
        pivot.addQueryListener(object : QueryListener { override fun queryChanged() { told++ } })
        pivot.setDice(setOf("b", "c"))
        assertEquals(1, told)
        assertEquals(listOf("x y", "n b 3 -", "s c 4 5"), pivot.table())
        assertEquals(listOf<Any?>(3.0, 9.0), pivot.groups!!.map { pivot.getValue(it as Group, sum) })
        // another replaces it
        ordered.setDice(setOf("d", "a"))
        assertEquals(listOf("x y", "n a 1 2", "s d - 6"), pivot.table())
        assertEquals(pivot.table(), ordered.table())
        assertEquals(listOf("y", "s d 6"), pivot.slice("d").table())
    }

    /** The dice of the query below set, whatever it was made by: the pivot and those made from it have it. */
    @Test
    fun setDiceOfTheQuery() {
        val items = query().drillDown("region", "shop", "item")
        val pivot = items.pivot(sum)
        val regions = pivot.drillUp()
        val shops = pivot.pivot(sum)
        assertEquals(listOf("x y", "n 4 2", "s 4 11"), regions.table())
        items.setDice(setOf("y"))
        assertEquals(listOf("y", "n a 2", "n b -", "s c 5", "s d 6"), pivot.table())
        assertEquals(listOf("y", "n 2", "s 11"), regions.table())
        assertEquals(listOf("a b c d", "n 2 - - -", "s - - 5 6"), shops.table())
        items.setDice(setOf("x"))
        assertEquals(listOf("a b c d", "n 1 3 - -", "s - - 4 -"), shops.table())
    }

    /** A pivot of a pivot has the values of the rows that this one has, not of those that the dice of its columns leaves out. */
    @Test
    fun pivotedAgain() {
        fun Query.totals() = groups!!.map { getValue(it as Group, sum) }
        val shops = query().drillDown("region", "shop", "item").dice(setOf("y")).pivot(sum).pivot(sum)
        assertEquals(listOf("a b c d", "n 2 - - -", "s - - 5 6"), shops.table())
        assertEquals(listOf<Any?>(2.0, 11.0), shops.totals())
        // and those made from it, in its rows
        assertEquals(listOf("c d", "s 5 6"), shops.dice(setOf("s")).table())
        assertEquals(listOf("a b c d", "(all) 2 - 5 6"), shops.collapse().table())
        assertEquals(listOf("a b c d", "2 - 5 6"), shops.drillUp().table())
        assertEquals(listOf("n s", "2 11"), shops.pivot(sum).table())
        assertEquals(listOf<Any?>(13.0), shops.pivot(sum).totals())
        // without a dice
        val all = query().drillDown("region", "shop", "item").pivot(sum).pivot(sum)
        assertEquals(listOf("a b c d", "n 3 3 - -", "s - - 9 6"), all.table())
        // set on the pivot below, or on this one
        val pivot = query().drillDown("region", "shop", "item").dice(setOf("y")).pivot(sum)
        val again = pivot.pivot(sum)
        pivot.setDice(setOf("a", "d"))
        assertEquals(listOf("a d", "n 2 -", "s - 6"), again.table())
        again.setDice(setOf("s"))
        assertEquals(listOf("d", "s 6"), again.table())
    }

    /** The rows of a pivot of a pivot in the order of what they have. */
    @Test
    fun pivotedAgainAndOrdered() {
        // the regions by their y: s, n (1, 2); by all: n, s (5, 13)
        val df = columnStoreOf(
            "region" to dataColumnOf(String::class, listOf("n", "n", "s", "s")),
            "shop" to dataColumnOf(String::class, listOf("a", "a", "b", "b")),
            "item" to dataColumnOf(String::class, listOf("x", "y", "x", "y")),
            "units" to IntColumn(intArrayOf(3, 2, 12, 1)),
        )
        val sum = df.getSum("units")!!
        val items = query(df).drillDown("region", "shop", "item")
        assertEquals(listOf("a b", "s - 1", "n 2 -"), items.dice(setOf("y")).pivot(sum).pivot(sum).order(sum).table())
        assertEquals(listOf("a b", "n 5 -", "s - 13"), items.pivot(sum).pivot(sum).order(sum).table())
    }

    /** A pivot by a column of the pivot that it is made from has the values of this column. */
    @Test
    fun pivotedAgainByAColumn() {
        val pivot = shops()
        assertEquals(listOf("a b c d", "n 1 3 - -", "s - - 4 -"), pivot.pivot(pivot.aggregations[0]).table())
        assertEquals(listOf("a b c d", "n 2 - - -", "s - - 5 6"), pivot.pivot(pivot.aggregations[1]).table())
    }

    /** By a column of a pivot two levels below: over all the items of the levels between. */
    @Test
    fun pivotedAgainByAColumnFurtherBelow() {
        val shops = shops()
        val regions = shops.pivot(sum)
        // x: n 1 + 3, s 4; y: n 2, s 5 + 6
        assertEquals(listOf("n s", "4 4"), regions.pivot(shops.aggregations[0]).table())
        assertEquals(listOf("n s", "2 11"), regions.pivot(shops.aggregations[1]).table())
        // the first level below is that of the shops
        assertEquals(listOf("n s", "3 -"), regions.pivot(regions.aggregations[0]).table())
        // without the shop a
        val diced = query().drillDown("region", "shop", "item")
        val few = shops.dice(setOf("b", "c", "d"))
        assertEquals(listOf("n s", "3 4"), few.pivot(sum).pivot(few.aggregations[0]).table())
        assertEquals(listOf("n s", "2 11"), diced.dice(setOf("y")).pivot(sum).let { it.pivot(sum).pivot(it.aggregations[0]) }.table())
    }

    @Test
    fun noLevelInTheRows() {
        val pivot = query().drillDown("item").pivot(sum)
        assertEquals(listOf("x y", "8 13"), pivot.table())
        assertFailsWith<IllegalStateException> { pivot.dice(setOf("a")).groups }
        assertFailsWith<IllegalStateException> { pivot.slice("a").groups }
        assertFailsWith<IllegalStateException> { pivot.collapse().groups }
        assertFailsWith<IllegalStateException> { pivot.drillUp().groups }
        assertFailsWith<IllegalStateException> { pivot.pivot(sum) }
    }
}

@Suppress("UNCHECKED_CAST")
private fun DataFrame<*, *, *>.untyped(): DataFrame<Any?, Any?, Any?> = this as DataFrame<Any?, Any?, Any?>
