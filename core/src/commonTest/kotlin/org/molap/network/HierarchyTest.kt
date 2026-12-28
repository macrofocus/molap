/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.network

import org.molap.dataframe.DataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.dataframe.GroupAggregations
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.filter
import org.molap.dataframe.filterRows
import org.molap.dataframe.groupBy
import org.molap.dataframe.readValues
import org.molap.graph.ExperimentalGraphApi
import org.molap.graph.IntegrityException
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HierarchyTest {
    //  Ada ─ Bob ─ Dan
    //      └ Cid ─ Eve ─ Fay        Gus
    private val staff = columnStoreOf(
        "employee" to dataColumnOf("Dan", "Ada", "Bob", "Cid", "Eve", "Fay", "Gus"),
        "manager" to dataColumnOf(String::class, listOf("Bob", null, "Ada", "Ada", "Cid", "Eve", null)),
        "salary" to dataColumnOf(Int::class, listOf(10, 100, 40, null, 20, 5, 7)),
        "site" to dataColumnOf(String::class, listOf("ZH", "ZH", "GE", "ZH", null, "GE", "BE")),
    )

    private fun DataFrame<*, String, *>.table() = columns().associateWith { readValues(it).toList() }
    private fun DataFrame<*, String, *>.values(column: String) = readValues(column).toList()

    @Test
    fun whereEachRowIs() {
        val placed = staff.hierarchy("employee", "manager").nodes {
            level(into = "level")
            path(into = "path")
            path(into = "sites", column = "site", separator = " > ")
            root(into = "head")
            root(into = "of", column = "salary")
            leaf(into = "leaf")
            descendants(into = "below")
        }
        assertEquals(staff.table() + mapOf(
            "level" to listOf<Any?>(2, 0, 1, 1, 2, 3, 0),
            "path" to listOf("Ada/Bob/Dan", "Ada", "Ada/Bob", "Ada/Cid", "Ada/Cid/Eve", "Ada/Cid/Eve/Fay", "Gus"),
            "sites" to listOf("ZH > GE > ZH", "ZH", "ZH > GE", "ZH > ZH", "ZH > ZH > ", "ZH > ZH >  > GE", "BE"),
            "head" to listOf("Ada", "Ada", "Ada", "Ada", "Ada", "Ada", "Gus"),
            "of" to listOf(100, 100, 100, 100, 100, 100, 7),
            "leaf" to listOf(true, false, false, false, false, true, true),
            "below" to listOf(0, 5, 1, 2, 1, 0, 0),
        ), placed.table())
        assertFailsWith<IllegalArgumentException> { staff.hierarchy("employee", "manager").nodes { level(into = "site") } }
        assertFailsWith<IllegalArgumentException> { staff.hierarchy("employee", "manager").nodes { path(into = "p", column = "nothing") } }
    }

    @Test
    fun totalsOfARowAndOfAllBelowIt() {
        val hierarchy = staff.hierarchy("employee", "manager")
        val totals = hierarchy.rollUp {
            count("people")
            sum("salary", into = "salaries")
            mean("salary", into = "average")
            max("salary", into = "highest")
            min("site", into = "site1")
            countDistinct("site", into = "sites")
            median("salary", into = "median")
        }
        assertEquals(staff.table() + mapOf(
            "people" to listOf<Any?>(1, 6, 2, 3, 2, 1, 1),
            "salaries" to listOf(10L, 175L, 50L, 25L, 25L, 5L, 7L),
            "average" to listOf(10.0, 35.0, 25.0, 12.5, 12.5, 5.0, 7.0),
            "highest" to listOf(10, 100, 40, 20, 20, 5, 7),
            "site1" to listOf("ZH", "GE", "GE", "GE", "GE", "GE", "BE"),
            "sites" to listOf(1, 3, 2, 3, 2, 1, 1),
            "median" to listOf(10.0, 20.0, 25.0, 12.5, 12.5, 5.0, 7.0),
        ), totals.table())
        val below = hierarchy.rollUp(below = true) {
            count("people")
            sum("salary", into = "salaries")
            mean("salary", into = "average")
            max("salary", into = "highest")
            countDistinct("site", into = "sites")
            median("salary", into = "median")
            std("salary", into = "deviation")
            custom("rows", Int::class) { it.rowCount }
        }
        assertEquals(staff.table() + mapOf(
            "people" to listOf<Any?>(0, 5, 1, 2, 1, 0, 0),
            "salaries" to listOf(0L, 75L, 10L, 25L, 5L, 0L, 0L),
            "average" to listOf(Double.NaN, 18.75, 10.0, 12.5, 5.0, Double.NaN, Double.NaN),
            "highest" to listOf(null, 40, 10, 20, 5, null, null),
            "sites" to listOf(0, 3, 1, 2, 1, 0, 0),
            "median" to listOf(null, 15.0, 10.0, 12.5, 5.0, null, null),
            "rows" to listOf(0, 5, 1, 2, 1, 0, 0),
        ), below.table() - "deviation")
        assertTrue((below.values("deviation")[0] as Double).isNaN())
        // a column of the name is there already
        assertFailsWith<IllegalArgumentException> { hierarchy.rollUp { sum("salary") } }
        assertFailsWith<IllegalArgumentException> { hierarchy.rollUp { sum("wage", into = "w") } }
        assertEquals(staff.table(), hierarchy.rollUp {}.table())
    }

    @Test
    fun rowsThatAreNoHierarchy() {
        fun of(vararg pairs: Pair<Any?, Any?>) = columnStoreOf(
            "id" to dataColumnOf(String::class, pairs.map { it.first }), "parent" to dataColumnOf(String::class, pairs.map { it.second }),
        )
        val cycle = assertFailsWith<IntegrityException> { of("x" to null, "d" to "c", "c" to "b", "b" to "c", "a" to "x").hierarchy("id", "parent") }
        assertEquals(listOf<Any?>("c", "b"), cycle.keys)
        assertTrue("c → b → c" in cycle.message!!, cycle.message)
        val long = assertFailsWith<IntegrityException> { of(*Array(100) { "$it" to "${(it + 1) % 100}" }).hierarchy("id", "parent") }
        assertEquals(100, long.keys.size)
        assertTrue(long.message!!.length < 200, long.message)
        assertEquals(listOf<Any?>("a"), assertFailsWith<IntegrityException> { of("a" to null, "a" to null).hierarchy("id", "parent") }.keys)
        assertFailsWith<IntegrityException> { of("a" to null, null to "a").hierarchy("id", "parent") }
        assertFailsWith<IllegalArgumentException> { of("a" to null).hierarchy("id", "above") }
        // its own parent: at the top
        assertEquals(listOf<Any?>(0, 1), of("a" to "a", "b" to "a").hierarchy("id", "parent").nodes { level("level") }.values("level"))

        val orphans = of("a" to "z", "b" to "a", "c" to "y", "d" to "z")
        assertEquals(listOf<Any?>("z", "y"), assertFailsWith<IntegrityException> { orphans.hierarchy("id", "parent") }.keys)
        val dropped = orphans.hierarchy("id", "parent", missing = MissingNodes.DROP).nodes { path("path") }
        assertEquals(listOf<Any?>("a", "a/b", "c", "d"), dropped.values("path"))
        val added = orphans.hierarchy("id", "parent", missing = MissingNodes.ADD).nodes { path("path"); descendants("below") }
        assertEquals(listOf<Any?>("z/a", "z/a/b", "y/c", "z/d", "z", "y"), added.values("path"))
        assertEquals(listOf<Any?>(1, 0, 0, 0, 3, 1), added.values("below"))
        assertEquals(listOf<Any?>("z", "a", "y", "z", null, null), added.values("parent"))
    }

    @Test
    fun noRowsAndKeysOfOtherClasses() {
        val none = columnStoreOf("id" to dataColumnOf(Int::class, emptyList()), "parent" to dataColumnOf(Int::class, emptyList()))
        val empty = none.hierarchy("id", "parent")
        assertEquals(0, empty.nodes { level("l"); path("p"); root("r"); leaf("f"); descendants("d") }.rowCount)
        assertEquals(0, empty.rollUp(below = true) { sum("id", "s"); median("id", "m"); max("id", "x"); countDistinct("id", "n") }.rowCount)
        // an Int and the Long and the Double of the same number are one key
        for (parents in listOf(dataColumnOf(Long::class, listOf(null, 1L, 2L)), dataColumnOf(Double::class, listOf(null, 1.0, 2.0)))) {
            val numbers = columnStoreOf("id" to dataColumnOf(1, 2, 3), "parent" to parents)
            assertEquals(listOf<Any?>("1", "1.2", "1.2.3"), numbers.hierarchy("id", "parent").nodes { path("p", separator = ".") }.values("p"))
        }
    }

    /** Of classes without a column of their own too: NaN is no number, the first of equal values is taken. */
    @Test
    fun smallestAndLargestOfAnyNumbers() {
        val table = columnStoreOf(
            "id" to dataColumnOf(1, 2, 3, 4),
            "in" to dataColumnOf(Int::class, listOf(null, 1, 1, 3)),
            "double" to dataColumnOf(Double::class, listOf(1.0, Double.NaN, 3.5, Double.NaN)),
            "any" to dataColumnOf(Any::class, listOf(1.5, Double.NaN, 3.5, Double.NaN)),
            "float" to dataColumnOf(Float::class, listOf(1.5f, Float.NaN, 3.5f, Float.NaN)),
            "text" to dataColumnOf(Any::class, listOf("x", null, "a", "x")),
        )
        val ends = table.hierarchy("id", "in").rollUp { for (c in listOf("double", "any", "float", "text")) { min(c, into = "min $c"); max(c, into = "max $c") } }
        for ((column, values) in mapOf("min double" to listOf(1.0, 3.5), "max double" to listOf(3.5, 3.5), "min any" to listOf(1.5, 3.5), "max any" to listOf(3.5, 3.5), "min float" to listOf(1.5, 3.5), "max float" to listOf(3.5, 3.5))) {
            assertEquals(values, listOf(0, 2).map { (ends.values(column)[it] as Number).toDouble() }, column)
        }
        assertTrue((ends.values("max double")[1] as Double).isNaN())
        assertEquals(listOf<Any?>(null, null), listOf(ends.values("max any")[1], ends.values("max float")[3]))
        assertEquals(listOf<Any?>("a", null, "a", "x"), ends.values("min text"))
    }

    /** A link that is there twice is no second parent. */
    @Test
    fun aLinkThatIsThereTwice() {
        val n = 20_000
        val nodes = columnStoreOf("id" to dataColumnOf(Int::class, List(n) { it }))
        val links = columnStoreOf("a" to dataColumnOf(Int::class, List(n) { maxOf(0, it - 1) }), "b" to dataColumnOf(Int::class, List(n) { maxOf(1, it) }))
        assertEquals(n, networkOf(nodes, "id", links, "a", "b").rollUp { count("n") }.values("n")[0])
    }

    /** A function of the caller sees the rows of the table; a view for each group does not make it as slow as their square. */
    @Test
    fun aFunctionOfTheRowsBelow() {
        val rows = staff.hierarchy("employee", "manager").rollUp { custom("rows", String::class) { group -> group.rows().joinToString() + ":" + group.readValues("site").joinToString() } }
        assertEquals("0, 1, 2, 3, 4, 5:ZH, ZH, GE, ZH, null, GE", rows.values("rows")[1])
        assertEquals("0, 2:ZH, GE", rows.values("rows")[2])
        val n = 100_000
        val many = columnStoreOf("id" to dataColumnOf(Int::class, List(n) { it }), "in" to dataColumnOf(Int::class, List(n) { if (it == 0) null else (it - 1) / 10 }))
        assertEquals(n, many.hierarchy("id", "in").rollUp { custom("n", Int::class) { it.rowCount } }.values("n")[0])
    }

    /** Neither recursion nor a pair for each of the rows above another, but where the aggregation needs them. */
    @Test
    fun aLongChain() {
        val n = 100_000
        val chain = columnStoreOf(
            "id" to dataColumnOf(Int::class, List(n) { it }),
            "parent" to dataColumnOf(Int::class, List(n) { if (it == n - 1) null else it + 1 }),
        )
        val hierarchy = chain.hierarchy("id", "parent")
        assertEquals(n - 1, hierarchy.nodes { level("level") }.values("level")[0])
        val sums = hierarchy.rollUp { sum("id", into = "sum"); mean("id", into = "mean"); min("id", into = "min") }
        assertEquals((n - 1L) * n / 2, sums.values("sum")[n - 1])
        assertEquals((n - 1) / 2.0, sums.values("mean")[n - 1])
        assertEquals(0, sums.values("min")[n - 1])
        val refused = assertFailsWith<IllegalArgumentException> { hierarchy.rollUp { median("id", into = "median") }.rowCount }
        assertTrue("${n * (n + 1L) / 2} pairs of a row and one above it, with a limit of" in refused.message!!, refused.message)
        assertFailsWith<IllegalArgumentException> { hierarchy.nodes { path("path") }.rowCount }
        val cycle = columnStoreOf("id" to dataColumnOf(Int::class, List(n) { it }), "parent" to dataColumnOf(Int::class, List(n) { (it + 1) % n }))
        assertEquals(n, assertFailsWith<IntegrityException> { cycle.hierarchy("id", "parent") }.keys.size)
    }

    @Test
    fun aHierarchyFollowsItsTable() {
        val table = MutableColumnStoreDataFrame(staff)
        val hierarchy = table.hierarchy("employee", "manager")
        val placed = hierarchy.nodes { path("path") }
        val totals = hierarchy.rollUp { sum("salary", into = "salaries"); countDistinct("site", into = "sites") }
        assertEquals(175L, totals.values("salaries")[1])
        val graph = hierarchy.graph.descent()
        table.setValueAt(5, "salary", 1005)
        assertEquals(listOf<Any?>(10L, 1175L, 50L, 1025L, 1025L, 1005L, 7L), totals.values("salaries"))
        assertTrue(graph === hierarchy.graph.descent(), "a value that is not a key leaves the order as it is")
        // Eve and those below go to Gus
        table.setValueAt(4, "manager", "Gus")
        assertEquals(listOf<Any?>(10L, 150L, 50L, 0L, 1025L, 1005L, 1032L), totals.values("salaries"))
        assertEquals("Gus/Eve/Fay", placed.values("path")[5])
        // a circle, told until it is repaired
        table.setValueAt(6, "manager", "Fay")
        assertEquals(listOf<Any?>("Gus", "Eve", "Fay").toSet(), assertFailsWith<IntegrityException> { hierarchy.check() }.keys.toSet())
        assertFailsWith<IntegrityException> { totals.rowCount }
        table.setValueAt(6, "manager", null)
        assertEquals(1032L, totals.values("salaries")[6])
    }

    /** During the event of an edit everything read is of the state after it, whatever the way it is read. */
    @Test
    fun readDuringTheEventOfAnEdit() {
        for (missing in MissingNodes.entries) {
            val table = MutableColumnStoreDataFrame(staff)
            val seen = ArrayList<Any?>()
            lateinit var totals: DataFrame<*, String, *>
            val listener = object : DataFrameListener<Int, String> {
                override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                    seen.add(totals.values("salaries")[1])
                }
            }
            val hierarchy = table.hierarchy("employee", "manager", missing)
            table.addDataFrameListener(listener)
            totals = hierarchy.rollUp { sum("salary", into = "salaries") }
            assertEquals(175L, totals.values("salaries")[1])
            table.setValueAt(0, "salary", 20)
            table.setValueAt(0, "manager", null)
            assertEquals(listOf<Any?>(185L, 165L), seen, "$missing")
        }
    }

    /** A hierarchy of a view: its rows are those of the view, by their position. */
    @Test
    fun ofAFilteredTable() {
        val some = staff.filter("employee != 'Bob'")
        val hierarchy = some.hierarchy("employee", "manager", MissingNodes.DROP)
        assertEquals(listOf<Any?>("Dan", "Ada", "Ada/Cid", "Ada/Cid/Eve", "Ada/Cid/Eve/Fay", "Gus"), hierarchy.nodes { path("path") }.values("path"))
        assertEquals(listOf<Any?>(10L, 125L, 25L, 25L, 5L, 7L), hierarchy.rollUp { sum("salary", into = "s") }.values("s"))
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Several parents: a list of parts

    private val parts = columnStoreOf(
        "part" to dataColumnOf("bike", "wheel", "spoke", "screw", "frame", "bell"),
        "cost" to dataColumnOf(Double::class, listOf(50.0, 10.0, 0.5, 0.1, null, 3.0)),
        "maker" to dataColumnOf("A", "B", "C", "C", "A", "D"),
    )
    private val uses = columnStoreOf(
        "of" to dataColumnOf("bike", "bike", "wheel", "wheel", "frame", "bike"),
        "uses" to dataColumnOf("wheel", "frame", "spoke", "screw", "screw", "screw"),
        "pieces" to dataColumnOf(Int::class, listOf(2, 1, 32, 4, 10, null)),
    )

    private fun list(uses: DataFrame<*, String, *> = this.uses) = networkOf(parts, "part", uses, "of", "uses", weight = "pieces")

    @Test
    fun severalParents() {
        val network = list()
        // 2 wheels of 4 screws and a frame of 10
        assertEquals(mapOf(
            "part" to listOf<Any?>("wheel", "spoke", "screw", "frame"),
            "cost" to listOf<Any?>(10.0, 0.5, 0.1, null),
            "maker" to listOf<Any?>("B", "C", "C", "A"),
            "n" to listOf<Any?>(2.0, 64.0, 18.0, 1.0),
        ), network.quantities("bike", into = "n").table())
        assertEquals(0, network.quantities("bell", into = "n").rowCount)
        assertFailsWith<IllegalArgumentException> { network.quantities("car", into = "n").rowCount }
        assertFailsWith<IllegalArgumentException> { network.quantities("bike", into = "cost") }

        val costs = network.rollUp("pieces") { sum("cost", into = "total") }.values("total").map { it as Double }
        // the wheel: 10 + 32 × 0.5 + 4 × 0.1; the frame: 10 × 0.1; the bike: 50 + 2 wheels + the frame
        for ((expected, actual) in listOf(50 + 2 * 26.4 + 1.0, 26.4, 0.5, 0.1, 1.0, 3.0) zip costs) assertEquals(expected, actual, 1e-9)
        val below = network.rollUp("pieces", below = true) { sum("cost", into = "total") }.values("total").map { it as Double }
        for ((expected, actual) in listOf(2 * 26.4 + 1.0, 16.4, 0.0, 0.0, 1.0, 0.0) zip below) assertEquals(expected, actual, 1e-9)
        assertFailsWith<IllegalArgumentException> { network.rollUp("pieces") { count("n") } }

        // each part once, however many ways lead to it
        val once = network.rollUp { count("parts"); sum("cost", into = "sum"); countDistinct("maker", into = "makers"); max("cost", into = "dearest"); last("part", into = "last") }
        assertEquals(listOf<Any?>(5, 3, 1, 1, 2, 1), once.values("parts"))
        assertEquals(60.6, once.values("sum")[0] as Double, 1e-9)
        assertEquals(listOf<Any?>(3, 2, 1, 1, 2, 1), once.values("makers"))
        assertEquals(listOf<Any?>(50.0, 10.0, 0.5, 0.1, 0.1, 3.0), once.values("dearest"))
        assertEquals(listOf<Any?>("frame", "screw", "spoke", "screw", "frame", "bell"), once.values("last"))
        assertFailsWith<IllegalArgumentException> { network.rollUp(limit = 10) { count("n") }.rowCount }
        assertEquals(6, network.rollUp(limit = 13) { count("n") }.rowCount)

        val round = columnStoreOf("of" to dataColumnOf("bike", "wheel", "spoke"), "uses" to dataColumnOf("wheel", "spoke", "wheel"), "pieces" to dataColumnOf(1, 1, 1))
        assertEquals(listOf<Any?>("wheel", "spoke"), assertFailsWith<IntegrityException> { list(round).rollUp { count("n") }.rowCount }.keys)
        assertFailsWith<IntegrityException> { list(round).quantities("bike", "n").rowCount }
        val negative = columnStoreOf("of" to dataColumnOf("bike"), "uses" to dataColumnOf("wheel"), "pieces" to dataColumnOf(-1))
        assertFailsWith<IllegalArgumentException> { list(negative).quantities("bike", "n").rowCount }
        assertFailsWith<IllegalArgumentException> { networkOf(parts, "part", uses, "of", "uses", directed = false).rollUp { count("n") } }
    }

    @Test
    fun quantitiesInAHierarchy() {
        val table = columnStoreOf(
            "id" to dataColumnOf(1, 2, 3, 4),
            "in" to dataColumnOf(Int::class, listOf(null, 1, 2, 1)),
            "pieces" to dataColumnOf(Int::class, listOf(null, 2, 3, 5)),
            "weight" to dataColumnOf(1.0, 10.0, 100.0, 1000.0),
        )
        val hierarchy = table.hierarchy("id", "in")
        assertEquals(listOf<Any?>(2.0, 6.0, 5.0), hierarchy.quantities(1, into = "n", quantity = "pieces").values("n"))
        assertEquals(listOf<Any?>(1 + 20 + 600 + 5000.0, 310.0, 100.0, 1000.0), hierarchy.rollUp("pieces") { sum("weight", into = "w") }.values("w"))
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Against the rows below each found one by one

    private val aggregations: GroupAggregations<String>.() -> Unit = {
        count("count")
        for (c in listOf("int", "double", "long")) {
            sum(c, into = "sum $c"); mean(c, into = "mean $c"); min(c, into = "min $c"); max(c, into = "max $c")
            median(c, into = "median $c"); std(c, into = "std $c"); nUnique(c, into = "unique $c")
        }
        min("text", into = "min text"); max("text", into = "max text"); countDistinct("text", into = "distinct")
        first("text", into = "first"); last("text", into = "last"); quantile("double", 0.3, into = "quantile"); product("small", into = "product")
        corr("double", "small", into = "corr"); custom("rows", String::class) { group -> group.readValues("id").joinToString() }
    }

    @Test
    fun asTheRowsBelowFoundOneByOne() {
        val random = Random(20261227)
        repeat(60) { round ->
            val n = random.nextInt(1, 40)
            val shuffled = (0 until n).shuffled(random)
            // the parents of each are among those before it in the shuffled order: no circles
            val tree = round % 2 == 0
            val above = List(n) { HashSet<Int>() }
            for (i in 1 until n) repeat(if (tree) random.nextInt(2) else random.nextInt(4)) { above[shuffled[i]].add(shuffled[random.nextInt(i)]) }
            fun <T> some(value: () -> T) = List(n) { if (random.nextInt(5) == 0) null else value() }
            val nodes = columnStoreOf(
                "id" to dataColumnOf(Int::class, List(n) { it * 7 }),
                "int" to dataColumnOf(Int::class, some { random.nextInt(-9, 10) }), "long" to dataColumnOf(Long::class, some { random.nextLong(-9, 10) }),
                "double" to dataColumnOf(Double::class, some { random.nextInt(-9, 10) / 4.0 }), "small" to dataColumnOf(Int::class, some { random.nextInt(-1, 2) }),
                "text" to dataColumnOf(String::class, some { "t" + random.nextInt(6) }),
                "parent" to dataColumnOf(Int::class, List(n) { above[it].firstOrNull()?.times(7) }),
            )
            val links = above.flatMapIndexed { row, parents -> parents.flatMap { p -> List(random.nextInt(1, 3)) { p * 7 to row * 7 } } }.shuffled(random)
            val linkTable = columnStoreOf("from" to dataColumnOf(Int::class, links.map { it.first }), "to" to dataColumnOf(Int::class, links.map { it.second }))
            fun allAbove(row: Int): Set<Int> = above[row].flatMapTo(HashSet()) { allAbove(it) + it }
            val every = List(n) { allAbove(it) }
            for (strict in listOf(false, true)) {
                val results = listOfNotNull(
                    networkOf(nodes, "id", linkTable, "from", "to").rollUp(below = strict, aggregations = aggregations),
                    if (tree) nodes.hierarchy("id", "parent").rollUp(below = strict, aggregations = aggregations) else null,
                )
                for (node in 0 until n) {
                    val rows = (0 until n).filter { node in every[it] || (!strict && it == node) }.toIntArray()
                    val expected = if (rows.isEmpty()) null else nodes.filterRows { rows }.groupBy().aggregate(aggregations)
                    for (result in results) for (column in result.columns()) {
                        if (nodes.columnIndex.contains(column)) continue
                        val actual = result.readValues(column)[node]
                        if (expected != null) assertSame(expected.readValues(column)[0], actual, "$column of $node in round $round, below $strict")
                        else assertTrue(actual == null || actual == "" || actual is Number && actual.toDouble().let { it == 0.0 || it.isNaN() || column == "product" && it == 1.0 }, "$column of nothing: $actual")
                    }
                    for (result in results) for (column in result.columns()) if (expected != null && !nodes.columnIndex.contains(column)) assertEquals(expected.getColumnClass(column), result.getColumnClass(column), column)
                }
            }
        }
    }

    private fun assertSame(expected: Any?, actual: Any?, message: String) {
        if (expected is Double && actual is Double && (expected.isNaN() && actual.isNaN() || abs(expected - actual) < 1e-9)) return
        assertEquals(expected, actual, message)
    }

    @Test
    fun quantitiesAsTheSumOverEveryWay() {
        val random = Random(7)
        repeat(60) {
            val n = random.nextInt(1, 14)
            val links = List(random.nextInt(3 * n)) { Triple(random.nextInt(n), random.nextInt(n), random.nextInt(5) / 2.0) }.filter { it.first <= it.second }
            val nodes = columnStoreOf("id" to dataColumnOf(Int::class, List(n) { it }), "v" to dataColumnOf(Double::class, List(n) { random.nextInt(9).toDouble() }))
            val table = columnStoreOf(
                "from" to dataColumnOf(Int::class, links.map { it.first }), "to" to dataColumnOf(Int::class, links.map { it.second }), "q" to dataColumnOf(Double::class, links.map { it.third }),
            )
            // every way down, one by one
            val amounts = Array(n) { arrayOfNulls<Double>(n) }
            fun down(top: Int, node: Int, amount: Double) {
                amounts[top][node] = (amounts[top][node] ?: 0.0) + amount
                for ((from, to, q) in links) if (from == node && to != node) down(top, to, amount * q)
            }
            for (top in 0 until n) down(top, top, 1.0)
            val network = networkOf(nodes, "id", table, "from", "to", weight = "q")
            val totals = network.rollUp("q") { sum("v", into = "total") }.readValues("total")
            val v = nodes.readValues("v")
            for (top in 0 until n) {
                assertEquals((0 until n).sumOf { (amounts[top][it] ?: 0.0) * v[it] as Double }, totals[top] as Double, 1e-6)
                val found = network.quantities(top, into = "n")
                assertEquals((0 until n).filter { it != top && amounts[top][it] != null }.map { it to amounts[top][it] }, found.values("id").zip(found.values("n")))
            }
        }
    }
}
