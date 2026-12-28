/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.query

import org.molap.aggregates.AggregateDataFrame
import org.molap.aggregates.aggregation.AbstractAggregation
import org.molap.aggregates.aggregation.Aggregation
import org.molap.aggregates.aggregation.ConstantAggregation
import org.molap.aggregates.cube.Dimensions
import org.molap.aggregates.cube.Group
import org.molap.aggregates.cube.InMemoryCube
import org.molap.aggregates.cuboid.Cuboid
import org.molap.collection.UniversalComparator
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.getCount
import org.molap.dataframe.getMax
import org.molap.dataframe.getSum
import kotlin.math.min
import kotlin.random.Random
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The groups ordered by their values ([Query.order]). */
class OrderQueryTest {
    // the shops by the sum of their units: b, c, a (6, 7, 9); by their highest price: c, a, b (1, 2, 5); by their
    // rows: a, c, b (1, 2, 3)
    private val sales: ColumnStoreDataFrame<Int, String> = columnStoreOf(
        "shop" to dataColumnOf(String::class, listOf("a", "b", "b", "b", "c", "c")),
        "item" to dataColumnOf(String::class, listOf("x", "x", "y", "y", "x", "y")),
        "units" to IntColumn(intArrayOf(9, 4, 1, 1, 3, 4)),
        "price" to DoubleColumn(doubleArrayOf(2.0, 5.0, 1.0, 1.0, 1.0, 1.0)),
    )

    private fun AggregateDataFrame<String>.paths(): List<String> = rows().map { it!!.path.joinToString("") }

    // ---- by which aggregations

    @Test
    fun byTheAggregationGiven() {
        val byShop = sales.aggregate(sales.getSum("units")!!, sales.getMax("price"), sales.getCount("units")).drillDown("shop")
        assertEquals(listOf("b", "c", "a"), byShop.order(sales.getSum("units")!!).paths())
        assertEquals(listOf("c", "a", "b"), byShop.order(sales.getMax("price")).paths())
        assertEquals(listOf("a", "c", "b"), byShop.order(sales.getCount("units")).paths())
    }

    /** The ordered groups have the columns of the query, whatever they are ordered by. */
    @Test
    fun theColumnsStayThoseOfTheQuery() {
        val byShop = sales.aggregate(sales.getSum("units")!!, sales.getMax("price")).drillDown("shop")
        val ordered = byShop.order(sales.getMax("price"))
        assertEquals(listOf<String?>("shop", "Sum(units)", "Max(price)"), ordered.columns().toList())
        assertEquals<List<Any?>>(listOf(7.0, 9.0, 6.0), ordered.rows().map { ordered.getValueAt(it, "Sum(units)") })
        val query = InMemoryCube(sales.untyped()).query(sales.getSum("units")!!, sales.getMax("price")).drillDown("shop")
        assertContentEquals(query.aggregations, query.order(sales.getMax("price")).aggregations)
    }

    @Test
    fun byTheAggregationsOfTheQueryIfNoneIsGiven() {
        val byShop = sales.aggregate(sales.getMax("price"), sales.getSum("units")!!).drillDown("shop")
        assertEquals(listOf("c", "a", "b"), byShop.order().paths())
    }

    /** The second aggregation orders the groups the first leaves equal. */
    @Test
    fun bySeveralAggregations() {
        val byItem = sales.aggregate(sales.getCount("units")).drillDown("item", "shop")
        assertEquals(listOf("yb", "yc", "xc", "xa", "xb"), byItem.order(sales.getMax("price"), sales.getSum("units")!!).paths())
    }

    @Test
    fun byAnAggregationThatIsNotOfTheQuery() {
        val byShop = sales.aggregate(sales.getSum("units")!!).drillDown("shop")
        val ordered = byShop.order(sales.getMax("price"))
        assertEquals(listOf("c", "a", "b"), ordered.paths())
        assertEquals(listOf<String?>("shop", "Sum(units)"), ordered.columns().toList())
    }

    /** The groups of a pivot by their total, or by one of its columns. */
    @Test
    fun ofAPivot() {
        val pivot = sales.aggregate(sales.getSum("units")!!).drillDown("shop", "item").pivot(sales.getSum("units")!!)
        assertEquals(listOf<String?>("shop", "x", "y"), pivot.columns().toList())
        assertEquals(listOf("b", "c", "a"), pivot.order(sales.getSum("units")!!).paths())
        val query = InMemoryCube(sales.untyped()).query(sales.getSum("units")!!).drillDown("shop", "item").pivot(sales.getSum("units")!!)
        fun shops(ordered: Query) = ordered.groups!!.map { (it as Group).last }
        // y: none for a, 2 for b, 4 for c
        assertEquals(listOf<Any?>("a", "b", "c"), shops(query.order(query.aggregations[1])))
        // y - x: missing for a, -2 for b, 1 for c
        @Suppress("UNCHECKED_CAST")
        val difference = query.aggregations[1].substract(query.aggregations[0]) as Aggregation<Any?>
        assertEquals(listOf<Any?>(null, -2.0, 1.0), query.groups!!.map { query.getValue(it as Group, difference) })
        assertEquals(listOf<Any?>("a", "b", "c"), shops(query.order(difference)))
        // two levels left, by the totals of the shops first
        val twoLevels = sales.aggregate(sales.getSum("units")!!).drillDown("shop", "item", "price").pivot(sales.getSum("units")!!)
        assertEquals(listOf("by", "bx", "cx", "cy", "ax"), twoLevels.order(sales.getSum("units")!!).paths())
        // by its columns: the prices 1, 2 and 5, of which b has 2 and 4, c 7 and none, a none and 9
        assertEquals(listOf("ax", "bx", "by", "cx", "cy"), twoLevels.order().paths())
    }

    // the shops by their sum of y: a, b, c (1, 2, 3); of x, or of both: c, b, a (10, 50, 100; 13, 52, 101)
    private fun opposites(): ColumnStoreDataFrame<Int, String> = columnStoreOf(
        "shop" to dataColumnOf(String::class, listOf("a", "a", "b", "b", "c", "c")),
        "item" to dataColumnOf(String::class, listOf("x", "y", "x", "y", "x", "y")),
        "units" to IntColumn(intArrayOf(100, 1, 50, 2, 10, 3)),
    )

    /** The total of a row of a pivot is that of the items it shows, whatever was read before from the same data. */
    @Test
    fun ofAPivotOfSomeItems() {
        fun AggregateDataFrame<String>.values(column: String): List<Any?> = rows().map { getValueAt(it, column) }
        val sales = opposites()
        val sum = sales.getSum("units")!!
        fun of(item: String) = sales.aggregate(sum).drillDown("shop", "item").dice(setOf(item)).pivot(sum).order(sum)
        assertEquals(listOf("c", "b", "a"), of("x").paths())
        assertEquals(listOf("a", "b", "c"), of("y").paths())
        assertEquals<List<Any?>>(listOf(1.0, 2.0, 3.0), of("y").values("y"))

        // the totals of the shops read first
        for (some in listOf<(AggregateDataFrame<String>) -> AggregateDataFrame<String>>({ it.dice(setOf("y")) }, { it.slice("y") })) {
            val table = opposites()
            val units = table.getSum("units")!!
            val byShop = table.aggregate(units).drillDown("shop")
            assertEquals<List<Any?>>(listOf(101.0, 52.0, 13.0), byShop.values("Sum(units)"))
            assertEquals(listOf("a", "b", "c"), some(byShop.drillDown("item")).pivot(units).order(units).paths())
        }
    }

    /** Ordering a pivot by its totals leaves the other queries of the same data as they were. */
    @Test
    fun ofAPivotLeavesTheOtherQueriesAlone() {
        val sales = opposites()
        val sum = sales.getSum("units")!!
        val byShop = sales.aggregate(sum).drillDown("shop")
        val pivot = byShop.drillDown("item").dice(setOf("y")).pivot(sum)
        assertEquals(3, pivot.rowCount)
        assertEquals(6, byShop.drillDown("units").rowCount)
        assertEquals(listOf("a", "b", "c"), pivot.order(sum).paths())
        assertEquals<List<Any?>>(listOf(101.0, 52.0, 13.0), byShop.rows().map { byShop.getValueAt(it, "Sum(units)") })
    }

    @Test
    fun ofAPivotFollowsTheData() {
        val table = MutableColumnStoreDataFrame(opposites())
        val sum = table.getSum("units")!!
        val items = table.aggregate(sum).drillDown("shop", "item")
        val ordered = items.pivot(sum).order(sum)
        val orderedByY = items.dice(setOf("y")).pivot(sum).order(sum)
        assertEquals(listOf("c", "b", "a"), ordered.paths())
        assertEquals(listOf("a", "b", "c"), orderedByY.paths())
        table.setValueAt(3, "units", 80)
        assertEquals(listOf("c", "a", "b"), ordered.paths())
        assertEquals(listOf("a", "c", "b"), orderedByY.paths())
        table.setValueAt(5, "item", "x")
        assertEquals(listOf("c", "a", "b"), orderedByY.paths())
        table.setValueAt(1, "shop", "c")
        assertEquals(listOf("a", "c", "b"), orderedByY.paths())
    }

    /** The parents in the order of what the query keeps of them, whatever was read before from the same data. */
    @Test
    fun ofSomeItems() {
        for (readBefore in listOf(false, true)) {
            val sales = opposites()
            val sum = sales.getSum("units")!!
            val items = sales.aggregate(sum).drillDown("shop", "item")
            if (readBefore) assertEquals<List<Any?>>(listOf(101.0, 52.0, 13.0), items.drillUp().let { shops -> shops.rows().map { shops.getValueAt(it, "Sum(units)") } })
            assertEquals(listOf("ay", "by", "cy"), items.dice(setOf("y")).order(sum).paths(), "read before: $readBefore")
            assertEquals(listOf("cx", "bx", "ax"), items.dice(setOf("x")).order(sum).paths(), "read before: $readBefore")
        }
    }

    /**
     * On random data, with dices at any level and other cuboids of the cube read before: the parents in the order of
     * the totals of what the query keeps of them, equal ones in that of their first group, and their groups together.
     */
    @Test
    fun withinTheDices() {
        for (seed in 0 until 150) {
            val random = Random(seed)
            val names = listOf("a", "b", "c", "d").shuffled(random).take(2 + random.nextInt(3))
            val cells = List(30) { List(names.size) { if (random.nextInt(12) == 0) null else "k${random.nextInt(3)}" } }
            val units = List(cells.size) { if (random.nextInt(8) == 0) null else random.nextInt(-2, 5) }
            val df = columnStoreOf(
                *Array(names.size) { names[it] to dataColumnOf(String::class, cells.map { row -> row[it] }) },
                "units" to dataColumnOf(Int::class, units),
            )
            val sum = df.getSum("units")!!
            val cube = InMemoryCube(df.untyped()).query(sum)
            fun dices(): List<Set<Any?>?> = List(names.size) { if (random.nextBoolean()) null else setOf(null, "k0", "k1", "k2").filter { random.nextInt(3) > 0 }.toSet() }
            fun query(dices: List<Set<Any?>?>, levels: Int): Query = (0 until levels).fold(cube) { query, i ->
                query.drillDown(names[i]).let { if (dices[i] == null) it else it.dice(dices[i]) }
            }

            val dices = dices()
            repeat(random.nextInt(5)) {
                val other = query(if (random.nextBoolean()) dices else dices(), 1 + random.nextInt(names.size))
                for (group in other.groups!!) other.getValue(group as Group, sum)
            }
            val kept = cells.indices.filter { r -> names.indices.all { dices[it]?.contains(cells[r][it]) ?: true } }
            fun total(rows: List<Int>): Double? = rows.mapNotNull { units[it] }.let { if (it.isEmpty()) null else it.sum().toDouble() }
            fun rows(prefix: List<Any?>) = kept.filter { cells[it].subList(0, prefix.size) == prefix }

            val query = query(dices, names.size)
            assertOrder(query, "seed $seed", query.order(sum)) { listOf(total(rows(it))) }
            val pivot = query.pivot(sum)
            assertOrder(pivot, "seed $seed, pivot", pivot.order(sum)) { listOf(total(rows(it))) }
            // by its columns, one after the other
            val columns = kept.map { cells[it].last() }.distinct().sortedWith(nullsLast(naturalOrder()))
            assertEquals(columns.map { it.toString() }, pivot.aggregations.map { it.name })
            assertOrder(pivot, "seed $seed, pivot by its columns", pivot.order()) { prefix -> columns.map { column -> total(rows(prefix).filter { cells[it].last() == column }) } }
            // by a column and the total together: what the row has besides its last column
            if (columns.isNotEmpty()) {
                val others = sum.substract(pivot.aggregations.last()).untyped()
                assertOrder(pivot, "seed $seed, pivot by its other columns", pivot.order(others)) { prefix ->
                    val last = total(rows(prefix).filter { cells[it].last() == columns.last() })
                    listOf(if (last == null) null else total(rows(prefix))!! - last)
                }
            }
        }
    }

    /** That [ordered] has the groups of the [query] in the order of the [totals] of the first level, then the second ... */
    private fun assertOrder(query: Query, message: String, ordered: Query, totals: (List<Any?>) -> List<Double?>) {
        fun paths(query: Query): List<List<Any?>> = query.groups!!.map { (it as Group).path.toList() }
        val paths = paths(query)
        val expected = paths.sortedWith { a, b ->
            for (level in 1..a.size) {
                val x = a.subList(0, level)
                val y = b.subList(0, level)
                if (x == y) continue
                totals(x).zip(totals(y)).forEach { (s, t) -> compareValues(s, t).let { if (it != 0) return@sortedWith it } }
                return@sortedWith paths.indexOfFirst { it.subList(0, level) == x }.compareTo(paths.indexOfFirst { it.subList(0, level) == y })
            }
            0
        }
        assertEquals(expected, paths(ordered), message)
    }

    /** The groups of parents of the same total stay together, the parents in the order they first appear. */
    @Test
    fun ofParentsWithEqualTotals() {
        val sales = columnStoreOf(
            "shop" to dataColumnOf(String::class, listOf("b", "b", "a", "a", "c")),
            "item" to dataColumnOf(String::class, listOf("x", "y", "x", "y", "x")),
            "units" to IntColumn(intArrayOf(4, 1, 3, 2, 1)),
        )
        val sum = sales.getSum("units")!!
        val items = sales.aggregate(sum).drillDown("shop", "item")
        assertEquals(listOf("cx", "by", "bx", "ay", "ax"), items.order(sum).paths())
        assertEquals(items.order(sum).paths(), items.order(sum).order(sum).paths())
    }

    /** The columns a pivot is given are those shown: the total of a row is still that of all its items. */
    @Test
    fun ofAPivotOfGivenColumns() {
        val sales = opposites()
        val sum = sales.getSum("units")!!
        val pivot = InMemoryCube(sales.untyped()).query(sum).drillDown("shop", "item").pivot(sum, arrayOf("y"))!!
        fun shops(ordered: Query) = ordered.groups!!.map { (it as Group).last }
        assertEquals(listOf<Any?>("a", "b", "c"), shops(pivot.order()))
        assertEquals(listOf<Any?>("c", "b", "a"), shops(pivot.order(sum)))
        assertEquals(listOf<Any?>(101.0, 52.0, 13.0), pivot.groups!!.map { pivot.getValue(it as Group, sum) })
    }

    /** A column of a pivot has the values of the pivot it is asked of, which may be another than its own. */
    @Test
    fun byAColumnOfAnotherPivot() {
        val sales = opposites()
        val sum = sales.getSum("units")!!
        fun items() = InMemoryCube(sales.untyped()).query(sum).drillDown("shop", "item")
        fun Query.values(aggregation: Aggregation<Any?>) = groups!!.map { getValue(it as Group, aggregation) }
        val y = items().pivot(sum).aggregations[1]
        val other = items().pivot(sum)
        assertEquals(listOf<Any?>(1.0, 2.0, 3.0), other.values(y))
        assertEquals(listOf<Any?>("a", "b", "c"), other.order(y).groups!!.map { (it as Group).last })
        assertEquals(listOf<Any?>(3.0, 4.0, 5.0), other.values(y.add(ConstantAggregation(2)).untyped()))
        // the same cube, y left out of the second pivot
        val items = items()
        val all = items.pivot(sum)
        val x = items.dice(setOf("x")).pivot(sum)
        assertEquals(listOf<Any?>(null, null, null), x.values(all.aggregations[1]))
        assertEquals(listOf<Any?>(100.0, 50.0, 10.0), x.values(all.aggregations[0]))
        // a column over the total of its row
        assertEquals(listOf<Any?>(1.0, 1.0, 1.0), x.values(x.aggregations[0].divide(sum).untyped()))
        assertEquals(listOf<Any?>(1 / 101.0, 2 / 52.0, 3 / 13.0), all.values(all.aggregations[1].divide(sum).untyped()))
    }

    /** Groups of the same path from several cuboids, each by its own total. */
    @Test
    fun ofSeveralCuboids() {
        val byShop = InMemoryCube(sales.untyped()).query(sales.getSum("units")!!).drillDown("shop")
        val shops = byShop.cuboid!!
        val query = byShop.on(shops.collapse()!!, shops.dice(setOf("b", "c"))!!.collapse()!!, shops)
        val ordered = query.order()
        fun totals(groups: List<Any>?) = groups!!.map { "${(it as Group).last} ${query.getValue(it, query.aggregations[0]).toString().removeSuffix(".0")}" }
        assertEquals(listOf("b 6", "c 7", "a 9", "(all) 13", "(all) 22"), totals(ordered.groups))
        assertEquals(totals(reference(query)), totals(ordered.groups))
    }

    // ---- the order itself

    /** The order of the queries of one aggregation, over one to three levels, with equal, missing and NaN totals. */
    @Test
    fun theOrderOfTheParentsThenOfTheGroups() {
        for (seed in 0 until 12) {
            val random = Random(seed)
            val n = 90
            fun level(size: Int) = dataColumnOf(String::class, List(n) { "k${random.nextInt(size)}" })
            val df = columnStoreOf(
                "a" to level(4), "b" to level(5), "c" to level(4),
                "v" to dataColumnOf(Double::class, List(n) {
                    when (random.nextInt(10)) { in 0..3 -> null; 4 -> if (seed % 3 == 0) Double.NaN else 0.0; else -> random.nextInt(3).toDouble() }
                }),
            )
            for (aggregation in listOf<Aggregation<Any?>>(df.getSum("v")!!, df.getCount("v"))) {
                for (levels in listOf(listOf("a"), listOf("a", "b"), listOf("c", "a", "b"))) {
                    val query = InMemoryCube(df.untyped()).query(aggregation).drillDown(*levels.toTypedArray())
                    val expected = reference(query)
                    assertEquals(expected, query.order(aggregation).groups, "seed $seed, $levels, $aggregation")
                    assertEquals(expected, query.order().groups, "seed $seed, $levels, $aggregation, none given")
                    // a query already ordered is ordered again from its own order
                    assertEquals(expected, query.order().order().groups, "seed $seed, $levels, $aggregation, twice")
                }
            }
        }
    }

    /** The order computed the plain way: the query of the parents made, and the values read, at each comparison. */
    private fun reference(query: Query): List<Any> {
        val universalComparator = UniversalComparator()
        fun rank(parent: Group) = query.groups!!.indexOfFirst { (it as Group).startsWith(parent) }
        fun compare(query: Query, o1: Group, o2: Group): Int {
            val length = min(o1.pathLength, o2.pathLength)
            if (length > 1 && o1.drillUp() !== o2.drillUp()) {
                val c = compare(query.drillUp(), o1.drillUp()!!, o2.drillUp()!!)
                return if (c != 0) c else rank(o1.drillUp()!!).compareTo(rank(o2.drillUp()!!))
            }
            for (aggregation in query.aggregations) {
                val c = universalComparator.compare(query.getValue(o1, aggregation), query.getValue(o2, aggregation))
                if (c != 0) return c
            }
            return o1.pathLength.compareTo(o2.pathLength)
        }
        return query.groups!!.sortedWith { a, b -> compare(query, a as Group, b as Group) }
    }

    @Test
    fun followsTheData() {
        val table = MutableColumnStoreDataFrame(sales)
        val ordered = table.aggregate(table.getSum("units")!!).drillDown("shop", "item").order(table.getSum("units")!!)
        assertEquals(listOf("by", "bx", "cx", "cy", "ax"), ordered.paths())
        table.setValueAt(0, "units", 1)
        assertEquals(listOf("ax", "by", "bx", "cx", "cy"), ordered.paths())
        assertEquals<Any?>(1.0, ordered.getValueAt(ordered.getRowKey(0), "Sum(units)"))
        table.setValueAt(5, "item", "z")
        assertEquals(listOf("ax", "by", "bx", "cx", "cz"), ordered.paths())
        assertEquals(4, ordered.getRowAddress(ordered.getRowKey(4)))
    }

    /** A dice changed on the query ordered, or on one above it, whoever is told first. */
    @Test
    fun followsTheDice() {
        val dice = InMemoryCube(sales.untyped()).query(sales.getSum("units")!!).drillDown("shop").dice(setOf("a", "b"))
        val ordered = dice.drillDown("item").order(sales.getSum("units")!!)
        var told: List<String>? = null
        fun paths() = ordered.groups!!.map { (it as Group).path.joinToString("") }
        ordered.addQueryListener(object : QueryListener { override fun queryChanged() { told = paths() } })
        assertEquals(listOf("by", "bx", "ax"), paths())
        dice.setDice(setOf("a", "c"))
        assertEquals(listOf("cx", "cy", "ax"), told)
        assertEquals(listOf("cx", "cy", "ax"), paths())
    }

    // ---- what it costs

    /**
     * Ordering adds nothing to the listeners of the query, however many the groups and the runs, and computes the value
     * of a group once a run (a listener was added, and the values computed again, at each comparison).
     */
    @Test
    fun aRunComputesEachValueOnceAndLeavesNoListener() {
        val n = 400
        val df = columnStoreOf(
            "a" to IntColumn(IntArray(n) { it % 20 }), "b" to IntColumn(IntArray(n) { it / 20 }),
            "v" to DoubleColumn(DoubleArray(n) { (it * 7919 % 101).toDouble() }),
        )
        val aggregation = CountingAggregation(df.getSum("v")!!)
        val query = CountingQuery(InMemoryCube(df.untyped()).query(aggregation).drillDown("a", "b"))
        val ordered = query.order(aggregation)
        assertEquals(1, query.listeners)
        for (run in 1..3) {
            aggregation.computed.clear()
            assertEquals(n, ordered.groups!!.size)
            assertEquals(1, query.listeners, "run $run")
            assertTrue(aggregation.computed.size <= n + 20, "run $run: ${aggregation.computed.size} groups computed")
            assertEquals(1, aggregation.computed.values.max(), "run $run")
            query.change()
        }
    }

    /** The query [query], the listeners added to it counted. */
    private class CountingQuery(private val query: Query) : AbstractQuery() {
        var listeners = 0

        override fun addWeakQueryListener(listener: QueryListener) {
            listeners++
            super.addWeakQueryListener(listener)
        }

        fun change() = notifyQueryChanged()

        override fun getValue(path: Group?, aggregation: Aggregation<Any?>): Any? = query.getValue(path, aggregation)
        override val dimensions: Dimensions? get() = query.dimensions
        override val aggregations: Array<Aggregation<Any?>> get() = query.aggregations
        override val groups: List<Any>? get() = query.groups
        override val cuboid: Cuboid? get() = query.cuboid
        override fun setDice(valuesSets: Set<Any?>) = query.setDice(valuesSets)
    }

    /** The [aggregation], how many times it is computed counted by group. */
    private class CountingAggregation(private val aggregation: Aggregation<Any?>) : AbstractAggregation<Any?>() {
        val computed = HashMap<Group?, Int>()
        override val type: KClass<out Any> get() = aggregation.type

        override fun compute(cuboid: Cuboid?, group: Group?): Any? {
            computed[group] = (computed[group] ?: 0) + 1
            return aggregation.compute(cuboid, group)
        }
    }
}

@Suppress("UNCHECKED_CAST")
private fun DataFrame<*, *, *>.untyped(): DataFrame<Any?, Any?, Any?> = this as DataFrame<Any?, Any?, Any?>

@Suppress("UNCHECKED_CAST")
private fun Aggregation<*>.untyped(): Aggregation<Any?> = this as Aggregation<Any?>
