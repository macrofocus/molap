/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.aggregates.cube.Group
import org.molap.aggregates.cube.InMemoryCube
import org.molap.aggregates.cuboid.Cuboid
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The groups of several cuboids side by side ([Query.on]). */
class CuboidsQueryTest {
    // the shops by the sum of their units: b, a (5, 10); by that of their y: a, b (1, 3)
    private val sales: ColumnStoreDataFrame<Int, String> = columnStoreOf(
        "shop" to dataColumnOf(String::class, listOf("a", "a", "b", "b")),
        "item" to dataColumnOf(String::class, listOf("x", "y", "x", "y")),
        "units" to IntColumn(intArrayOf(9, 1, 2, 3)),
    )
    private val sum = sales.getSum("units")!!

    @Suppress("UNCHECKED_CAST")
    private val cube = InMemoryCube(sales as DataFrame<Any?, Any?, Any?>).query(sum)

    private fun Query.rows(): List<String> = groups!!.map { "${(it as Group).path.joinToString(" ")} ${getValue(it, sum).toString().removeSuffix(".0")}" }

    @Test
    fun parentsAndChildrenOfAGroup() {
        val items = cube.drillDown("shop", "item")
        val group = cube.on(items.cuboid!!, items.drillUp().cuboid!!).groups!!.first() as Group
        assertEquals(listOf<Any?>("a", "x"), group.path.toList())
        assertEquals(listOf<Any?>("a"), group.drillUp()!!.path.toList())
        assertEquals(listOf<Any?>(), group.drillUp()!!.drillUp()!!.path.toList())
        assertNull(group.drillUp()!!.drillUp()!!.drillUp())
        assertEquals(listOf<Any?>("a", "x", 9), group.drillDown(9).path.toList())
        assertEquals(true, group.startsWith(group.drillUp()))
    }

    /** The columns in the order of the levels of the cuboids, the first ones first. */
    @Test
    fun theColumnsInTheOrderOfTheLevels() {
        for (levels in listOf(listOf("shop", "item", "units"), listOf("units", "item", "shop"), listOf("item", "units", "shop"))) {
            fun cuboid(vararg columns: String) = cube.drillDown(*columns).cuboid!!
            assertEquals<List<Any?>>(levels, cube.on(cuboid(*levels.toTypedArray())).dimensions!!.path.toList())
            assertEquals<List<Any?>>(levels, cube.on(cuboid(levels[0]), cuboid(levels[1], levels[0]), cuboid(levels[2])).dimensions!!.path.toList())
        }
    }

    /** By the totals of the parents, each over what its own cuboid keeps of it. */
    @Test
    fun ordered() {
        val items = cube.drillDown("shop", "item")
        val shops = items.drillUp()
        // the totals of the shops after their items
        assertEquals(listOf("b x 2", "b y 3", "b (all) 5", "a y 1", "a x 9", "a (all) 10"), cube.on(items.cuboid!!, shops.cuboid!!).order(sum).rows())
        // the shops of a cuboid with only its y by those: 1 for a, 3 for b
        val ofY = items.dice(setOf("y"))
        assertEquals(listOf("a y 1", "b y 3"), cube.on(ofY.cuboid!!).order(sum).rows())
        assertEquals(listOf("a y 1", "b y 3", "b (all) 5", "a (all) 10"), cube.on(ofY.cuboid!!, shops.cuboid!!).order(sum).rows())
        assertEquals(listOf("(all) (all) 15"), cube.on(items.cuboid!!, cube.cuboid!!).order(sum).rows().takeLast(1))
    }

    /** A cuboid whose levels are not in the order of the columns: its parents are still those the columns show. */
    @Test
    fun orderedWithTheLevelsInAnotherOrder() {
        fun rows(vararg cuboids: Cuboid) = cube.on(*cuboids).order(sum).rows()
        val items = cube.drillDown("shop", "item")
        val shopsOfAnItem = cube.drillDown("item").dice(setOf("y")).drillDown("shop")
        assertEquals(listOf("a y 1", "b y 3", "b x 2", "b y 3", "a y 1", "a x 9"), rows(items.cuboid!!, shopsOfAnItem.cuboid!!))
        assertEquals(listOf("(all) y 4", "(all) x 11", "b x 2"), rows(items.cuboid!!, cube.drillDown("item").cuboid!!).let { it.takeLast(2) + it.first() })
    }

    /** The groups after a change of the data, those of an order and of a data frame too: each told once. */
    @Test
    fun followsTheData() {
        val table = MutableColumnStoreDataFrame(sales)
        val sum = table.getSum("units")!!
        @Suppress("UNCHECKED_CAST")
        val cube = InMemoryCube(table as DataFrame<Any?, Any?, Any?>).query(sum)
        val items = cube.drillDown("shop", "item")
        val query = cube.on(items.cuboid!!, items.drillUp().cuboid!!)
        val ordered = query.order(sum)
        val df = query.asDataFrame(true)!!
        fun rows(query: Query) = query.groups!!.map { "${(it as Group).path.joinToString(" ")} ${query.getValue(it, sum).toString().removeSuffix(".0")}" }
        assertEquals(listOf("a x 9", "a y 1", "b x 2", "b y 3", "a (all) 10", "b (all) 5"), rows(query))
        assertEquals(listOf("b x 2", "b y 3", "b (all) 5", "a y 1", "a x 9", "a (all) 10"), rows(ordered))
        assertEquals<List<Any?>>(query.groups!!, df.rows().toList())
        val told = IntArray(2)
        listOf(query, ordered).forEachIndexed { i, q -> q.addQueryListener(object : QueryListener { override fun queryChanged() { told[i]++ } }) }
        table.setValueAt(0, "shop", "z")
        assertEquals(listOf("z x 9", "a y 1", "b x 2", "b y 3", "z (all) 9", "a (all) 1", "b (all) 5"), rows(query))
        assertEquals(listOf("a y 1", "a (all) 1", "b x 2", "b y 3", "b (all) 5", "z x 9", "z (all) 9"), rows(ordered))
        assertEquals(7, df.rowCount)
        assertEquals<List<Any?>>(query.groups!!, df.rows().toList())
        assertEquals(listOf(1, 1), told.toList())
    }

    /** So do the queries drilled down, or diced, from it. */
    @Test
    fun queriesMadeFromItFollowTheData() {
        val table = MutableColumnStoreDataFrame(sales)
        val sum = table.getSum("units")!!
        @Suppress("UNCHECKED_CAST")
        val cube = InMemoryCube(table as DataFrame<Any?, Any?, Any?>).query(sum)
        val query = cube.on(cube.drillDown("shop").cuboid!!, cube.cuboid!!).drillDown("item")
        val ofY = query.dice(setOf("y"))
        fun rows(query: Query) = query.groups!!.map { "${(it as Group).path.joinToString(" ")} ${query.getValue(it, sum).toString().removeSuffix(".0")}" }
        assertEquals(listOf("a x 9", "a y 1", "b x 2", "b y 3", "(all) x 11", "(all) y 4"), rows(query))
        assertEquals(listOf("a y 1", "b y 3", "(all) y 4"), rows(ofY))
        table.setValueAt(0, "item", "y")
        assertEquals(listOf("a y 10", "b x 2", "b y 3", "(all) y 13", "(all) x 2"), rows(query))
        assertEquals(listOf("a y 10", "b y 3", "(all) y 13"), rows(ofY))
    }

    /** A level of all the cuboids has the class of its column, another one also has (all). */
    @Test
    fun theClassesOfTheColumns() {
        val items = cube.drillDown("shop", "units")
        fun classes(vararg cuboids: Cuboid): List<Any?> {
            @Suppress("UNCHECKED_CAST")
            val df = cube.on(*cuboids).order(sum).asDataFrame(true) as DataFrame<Any?, Any?, Any?>
            assertEquals<List<Any?>>(df.columns().map { df.getColumnClass(it) }, df.columns().map { df.getColumn(it)!!.type })
            return df.columns().map { df.getColumnClass(it) }
        }
        assertEquals(listOf<Any?>(String::class, Int::class, Double::class), classes(items.cuboid!!))
        assertEquals(listOf<Any?>(String::class, Any::class, Double::class), classes(items.cuboid!!, items.drillUp().cuboid!!))
        assertEquals(listOf<Any?>(String::class, Any::class, Double::class), classes(items.cuboid!!, items.collapse().cuboid!!))
    }

    /** Each cuboid is drilled down by a column that none has, which is then the last one, and up again. */
    @Test
    fun drilledDown() {
        val items = cube.drillDown("shop", "item")
        val query = cube.on(items.drillUp().cuboid!!, cube.drillDown("item").cuboid!!, cube.cuboid!!)
        val units = query.drillDown("units")
        assertEquals(listOf<Any?>("shop", "item", "units"), units.dimensions!!.path.toList())
        assertEquals(
            listOf("a (all) 9 9", "a (all) 1 1", "b (all) 2 2", "b (all) 3 3", "(all) x 9 9", "(all) x 2 2", "(all) y 1 1", "(all) y 3 3", "(all) (all) 9 9", "(all) (all) 1 1", "(all) (all) 2 2", "(all) (all) 3 3"),
            units.rows(),
        )
        assertEquals(query.rows(), units.drillUp().rows())
        assertEquals(query.dimensions, units.drillUp().dimensions)
        val refused = assertFailsWith<IllegalStateException> { query.drillDown("units", "item") }
        assertTrue("drill down by item" in refused.message!!, refused.message)
    }

    /** A column that the data frame of one of the cuboids does not have is refused: the query still follows its data. */
    @Test
    fun drilledDownByAColumnThatIsNotThere() {
        // the units of the first two rows of the sales
        val table = MutableColumnStoreDataFrame(columnStoreOf("shop" to dataColumnOf(String::class, listOf("b", "c")), "units" to IntColumn(intArrayOf(9, 1))))
        @Suppress("UNCHECKED_CAST")
        val other = InMemoryCube(table as DataFrame<Any?, Any?, Any?>).query(sum)
        val shops = cube.drillDown("shop").cuboid!!
        val query = cube.on(shops, other.drillDown("shop").cuboid!!)
        for ((refusing, column) in listOf(query to "item", query to "typo", cube.on(shops) to "typo")) {
            val refused = assertFailsWith<IllegalStateException> { refusing.drillDown(column) }
            assertTrue("drill down by $column" in refused.message!!, refused.message)
        }
        assertEquals(listOf("a 9 9", "a 1 1", "b 2 2", "b 3 3", "b 9 9", "c 1 1"), query.drillDown("units").rows())
        table.setValueAt(0, "shop", "d")
        assertEquals(listOf("a 10", "b 5", "d 9", "c 1"), query.rows())
    }

    /** A cuboid given twice has its groups once, as many rows of the data frame as keys, whatever is made from it. */
    @Test
    fun aCuboidGivenTwice() {
        val shops = cube.drillDown("shop").cuboid!!
        val query = cube.on(shops, cube.cuboid!!, shops)
        assertEquals(listOf("a 10", "b 5", "(all) 15"), query.rows())
        val df = query.asDataFrame(true)!!
        assertEquals(3, df.rowCount)
        assertEquals(3, df.rowIndex.size)
        assertEquals(query.rows(), query.drillDown("item").drillUp().rows())
    }

    /** What is done to the last level of a query is done to that of each cuboid, if it is the last one for all. */
    @Test
    fun ofTheLastLevel() {
        val both = listOf(cube.drillDown("shop", "item"), cube.drillDown("item"))
        val operations = listOf<(Query) -> Query>({ it.dice(setOf("y")) }, { it.slice("x") }, { it.collapse() }, { it.drillUp() })
        fun on(queries: List<Query>) = cube.on(*Array(queries.size) { queries[it].cuboid!! })
        for (operation in operations) assertEquals(on(both.map(operation)).rows(), operation(on(both)).rows())
        assertEquals(listOf("a y 1", "b y 3", "(all) y 4"), on(both).dice(setOf("y")).rows())
        assertEquals(listOf("a 10", "b 5", "(all) 15"), on(both).drillUp().rows())
        assertEquals(on(both).dice(setOf("y")).rows(), on(both).order(sum).dice(setOf("y")).rows())
        // the last column is not a level of the shops
        val names = listOf("dice", "slice", "collapse", "drill up")
        val mixed = on(listOf(both[0], both[0].drillUp()))
        operations.forEachIndexed { i, operation ->
            val refused = assertFailsWith<IllegalStateException> { operation(mixed) }
            assertTrue(names[i] in refused.message!! && "item" in refused.message!!, refused.message)
            assertFailsWith<IllegalStateException> { operation(cube.on(cube.cuboid!!)) }
        }
        // two cuboids that become the same
        assertEquals(listOf("a 10", "b 5"), on(listOf(both[0].slice("x"), both[0].slice("y"))).drillUp().rows())
    }

    @Test
    fun refused() {
        val query = cube.on(cube.drillDown("shop", "item").cuboid!!)
        for (refusing in listOf(query, query.order(sum))) {
            for (pivot in listOf<() -> Query?>({ refusing.pivot(sum) }, { refusing.pivot(sum, arrayOf("x")) })) {
                assertTrue("pivot" in assertFailsWith<UnsupportedOperationException> { pivot() }.message!!)
            }
            assertTrue("dice" in assertFailsWith<UnsupportedOperationException> { refusing.setDice(setOf("x")) }.message!!)
        }
    }
}
