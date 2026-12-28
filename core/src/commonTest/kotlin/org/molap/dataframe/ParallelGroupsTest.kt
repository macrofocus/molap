/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.IntegerRangeUniqueIndex
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The chunked kernels of grouping and aggregating (parallelGroups.kt) give what the sequential ones give: the same groups
 * numbered in the same order, with the same first rows, by keys of every kind (strings in a dictionary, integers of a
 * narrow and of a wide range, longs, doubles with NaN and -0.0, booleans, nulls, several keys at once, views whose rows
 * are not those of their columns), and the same aggregations (sums of doubles and the means and correlations made of
 * them within a few ulps, added chunk by chunk). The chunked kernels are forced at every size (as they run on JS and
 * Wasm: one chunk after the other). The rows sorted within their groups and the first rows of each group are the same
 * rows in the same order. The groups of the rows sorted within their groups, recorded as they are sorted, are those
 * coded afresh, and follow the changes of the source.
 */
class ParallelGroupsTest {
    private val random = Random(7)

    @AfterTest
    fun reset() {
        ParallelGroups.forced = false
        ParallelGroups.byFirstChunks = false
    }

    private fun frame(vararg columns: Pair<String, DataColumn<*>>): ColumnStoreDataFrame<Int, String> =
        ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, columns[0].second.size - 1), columns.toList())

    private fun nulls(n: Int, every: Int): NullMask? = if (every > 0) NullMask.of(n) { random.nextInt(every) == 0 } else null

    private fun strings(n: Int, distinct: Int, nullEvery: Int = 0): DictionaryColumn<String> {
        val mask = nulls(n, nullEvery)
        return DictionaryColumn(IntArray(n) { if (mask != null && mask[it]) -1 else random.nextInt(distinct) }, List(distinct) { "s$it" }, String::class)
    }

    private fun ints(n: Int, from: Int, until: Int, nullEvery: Int = 0) = IntColumn(IntArray(n) { random.nextInt(from, until) }, nulls(n, nullEvery))

    private fun frameOf(n: Int): ColumnStoreDataFrame<Int, String> = frame(
        "dict" to strings(n, 37),
        "dictNulls" to strings(n, 5, nullEvery = 9),
        "wideDict" to strings(n, n / 2 + 1),
        "narrow" to ints(n, -20, 20),
        "narrowNulls" to ints(n, 0, 7, nullEvery = 5),
        "wide" to ints(n, Int.MIN_VALUE, Int.MAX_VALUE),
        "wideFew" to IntColumn(IntArray(n) { if (random.nextBoolean()) Int.MIN_VALUE + 1 else Int.MAX_VALUE - random.nextInt(3) }, nulls(n, 11)),
        "long" to LongColumn(LongArray(n) { random.nextLong(0, 50) * 1_000_000_007L }),
        "double" to DoubleColumn(DoubleArray(n) { when (random.nextInt(6)) { 0 -> Double.NaN; 1 -> -0.0; 2 -> 0.0; else -> random.nextInt(9) / 4.0 } }),
        "bool" to BooleanColumn(BooleanArray(n) { random.nextBoolean() }, nulls(n, 4)),
        "v" to DoubleColumn(DoubleArray(n) { random.nextDouble(-1000.0, 1000.0) }, nulls(n, 13)),
        "w" to DoubleColumn(DoubleArray(n) { if (random.nextInt(40) == 0) Double.NaN else random.nextDouble() * 10 }),
        "i" to ints(n, -1000, 1000, nullEvery = 7),
        "l" to LongColumn(LongArray(n) { random.nextLong(-1L shl 40, 1L shl 40) }),
        "row" to IntColumn(IntArray(n) { it }),
        // few distinct values: ties, kept in the order of their rows
        "tie" to DoubleColumn(DoubleArray(n) { random.nextInt(4).toDouble() }, nulls(n, 6)),
    )

    private val keySets = listOf(
        listOf("dict"), listOf("dictNulls"), listOf("wideDict"), listOf("narrow"), listOf("narrowNulls"), listOf("wide"), listOf("wideFew"),
        listOf("long"), listOf("double"), listOf("bool"),
        listOf("dict", "narrow"), listOf("dictNulls", "bool", "narrowNulls"), listOf("wide", "dict"), listOf("double", "long", "wideDict"),
        listOf("dict", "dictNulls", "narrow", "narrowNulls", "bool", "wideFew"),
        // each row a group of its own
        listOf("row"), listOf("narrow", "row", "dict"),
    )

    private fun <T> both(block: () -> T): Pair<T, T> {
        ParallelGroups.forced = false
        val sequential = block()
        ParallelGroups.forced = true
        val chunked = block()
        ParallelGroups.forced = false
        return sequential to chunked
    }

    /** The frames grouped: the column store itself, and views of it (a filter, a sort) whose rows are elsewhere in it. */
    private fun views(df: ColumnStoreDataFrame<Int, String>): List<DataFrame<*, String, *>> = listOf(
        df,
        df.filterRows { d -> (0 until d.rowCount).filter { it % 3 != 1 }.toIntArray() },
        df.sortBy("v"),
    )

    @Test
    fun sameGroups() {
        for (n in listOf(0, 1, 2, 3, 17, 1000, 20_000)) {
            val df = frameOf(maxOf(n, 1)).let { if (n == 0) it.filterRows { IntArray(0) } else it }
            for (view in if (n == 0) listOf(df) else views(df as ColumnStoreDataFrame<Int, String>)) {
                for (keys in keySets) {
                    val (sequential, chunked) = both { view.groups(keys) }
                    val what = "$keys of $n rows (${view::class.simpleName})"
                    assertEquals(sequential.count, chunked.count, "count by $what")
                    assertContentEquals(sequential.codes, chunked.codes, "codes by $what")
                    assertContentEquals(sequential.firsts, chunked.firsts, "firsts by $what")
                }
            }
        }
    }

    @Test
    fun hashCodesAsSequential() {
        // keys of every frequency, many partitions, groups first appearing late; more groups than one thread marks, too
        for (n in listOf(1, 5, 63, 64, 65, 1000, 50_000, 400_000)) {
            val keys = LongArray(n) { if (it < n / 2) random.nextLong(0, 30) else random.nextLong() }
            val expected = LongIntMap()
            val codes = IntArray(n) { expected.getOrPut(keys[it], expected.size) }
            ParallelGroups.forced = true
            val groups = hashCodes(keys.copyOf())
            assertEquals(expected.size, groups.count)
            assertContentEquals(codes, groups.codes)
            val firsts = IntArray(groups.count) { -1 }
            for (i in codes.indices) if (firsts[codes[i]] < 0) firsts[codes[i]] = i
            assertContentEquals(firsts, groups.firsts)
        }
    }

    /** NaN is no smallest or largest number, wherever it is in the group, unless there is no other. */
    @Test
    fun smallestAndLargestBesideNaN() {
        val nan = Double.NaN
        val groups = listOf(listOf(nan, 1.0, 3.0), listOf(1.0, nan, 3.0), listOf(3.0, 1.0, nan), listOf(nan, nan, -2.0), listOf(null, nan, 5.0),
            listOf(nan, null, nan), listOf(null, null, null), listOf(nan, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY))
        val smallest = listOf(1.0, 1.0, 1.0, -2.0, 5.0, nan, null, Double.NEGATIVE_INFINITY)
        val largest = listOf(3.0, 3.0, 3.0, -2.0, 5.0, nan, null, Double.POSITIVE_INFINITY)
        // the groups one after the other, and their rows in turn, so that each is in several chunks
        for (inTurn in listOf(false, true)) {
            val cells = if (inTurn) (0 until 3).flatMap { i -> groups.indices.map { g -> g to groups[g][i] } } else groups.flatMapIndexed { g, values -> values.map { g to it } }
            val df = columnStoreOf("g" to dataColumnOf(Int::class, cells.map { it.first }), "v" to dataColumnOf(Double::class, cells.map { it.second }))
            val (sequential, chunked) = both { df.groupBy("g").aggregate { min("v", into = "min"); max("v", into = "max") }.also { it.rowCount } }
            for (result in listOf(sequential, chunked)) {
                assertEquals<List<Any?>>(smallest, result.readValues("min").toList(), "smallest, in turn $inTurn")
                assertEquals<List<Any?>>(largest, result.readValues("max").toList(), "largest, in turn $inTurn")
            }
        }
    }

    @Test
    fun sameAggregations() {
        val df = frameOf(20_000)
        for (view in views(df)) {
            for (keys in listOf(listOf("dict"), listOf("narrow", "dictNulls"), listOf("wideDict"), listOf("double"), listOf("wideDict", "row", "narrow"))) {
                val (sequential, chunked) = both {
                    view.groupBy(*keys.toTypedArray()).aggregate {
                        count("count")
                        for (c in listOf("v", "w", "i", "l")) {
                            sum(c, into = "sum $c"); mean(c, into = "mean $c"); min(c, into = "min $c"); max(c, into = "max $c")
                            median(c, into = "median $c"); std(c, into = "std $c"); variance(c, into = "variance $c")
                            percentile(c, 90.0, into = "p90 $c")
                        }
                        corr("v", "i", into = "corr v i")
                        corr("w", "l", into = "corr w l")
                    }.toColumnStore()
                }
                for (column in sequential.columns()) {
                    val what = "$column by $keys (${view::class.simpleName})"
                    assertEquals(sequential.getColumnClass(column), chunked.getColumnClass(column), what)
                    val s = sequential.readValues(column)
                    val c = chunked.readValues(column)
                    assertEquals(s.size, c.size, what)
                    val added = column.startsWith("sum") || column.startsWith("mean") || column.startsWith("corr")
                    for (g in s.indices) {
                        val x = s[g]
                        val y = c[g]
                        if (added && x is Double && y is Double && !x.isNaN()) {
                            assertTrue(abs(x - y) <= 1e-9 * maxOf(1.0, abs(x)), "$what, group $g: $x and $y")
                        } else if (x != y && !(x is Double && y is Double && x.isNaN() && y.isNaN())) {
                            fail("$what, group $g: $x and $y")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun manyGroupsAggregatedByFirstChunks() {
        // each group's rows added in their order, wherever its first row is: the same values, sums to the bit
        val n = 20_000
        val df = frameOf(n)
        for (view in views(df)) {
            for (keys in listOf(listOf("wideDict"), listOf("wide"), listOf("dict", "narrow", "narrowNulls"), listOf("double"))) {
                val aggregate = {
                    view.groupBy(*keys.toTypedArray()).aggregate {
                        count("count")
                        for (c in listOf("v", "w", "i", "l")) { sum(c, into = "sum $c"); mean(c, into = "mean $c") }
                    }.toColumnStore()
                }
                val sequential = aggregate()
                ParallelGroups.forced = true
                ParallelGroups.byFirstChunks = true
                val chunked = aggregate()
                ParallelGroups.forced = false
                ParallelGroups.byFirstChunks = false
                for (column in sequential.columns()) {
                    val what = "$column by $keys (${view::class.simpleName})"
                    assertEquals(sequential.getColumnClass(column), chunked.getColumnClass(column), what)
                    assertContentEquals(sequential.readValues(column), chunked.readValues(column), what)
                }
            }
        }
    }

    @Test
    fun deterministicChunks() {
        // the same chunks for the same rows: the sums of doubles the same, run after run
        val df = frameOf(5000)
        ParallelGroups.forced = true
        val first = df.groupBy("dict").sum("v").toColumnStore().readValues("v")
        repeat(3) { assertContentEquals(first, df.groupBy("dict").sum("v").toColumnStore().readValues("v")) }
    }

    @Test
    fun sameRowsSortedWithinGroups() {
        val df = frameOf(20_000)
        val orders: List<Pair<String, (GroupBy<String>) -> GroupBy<String>>> = listOf(
            // no order: the rows of the groups interleaved, across the chunks of head
            "none" to { g -> g },
            "v" to { g -> g.sortBy("v") },
            "v desc" to { g -> g.sortByDescending("v") },
            "w desc (NaN)" to { g -> g.sortByDescending("w") },
            "i" to { g -> g.sortBy("i") },
            "l desc" to { g -> g.sortByDescending("l") },
            "dict" to { g -> g.sortBy("dictNulls") },
            "tie desc, i nulls first" to { g -> g.sortBy { "tie".desc() and "i".nullsFirst() } },
            "tie nulls first, dict desc, v" to { g -> g.sortBy { "tie".nullsFirst() and "dictNulls".desc() and "v".asc() } },
        )
        for (view in views(df)) {
            for (keys in listOf(listOf("dict"), listOf("wideDict"), listOf("narrow", "dictNulls"), listOf("bool"))) {
                for ((name, order) in orders) {
                    val what = "$name by $keys (${view::class.simpleName})"
                    val group = { order(view.groupBy(*keys.toTypedArray())) }
                    val (sorted, chunkedSorted) = both { group().concat().toColumnStore().readValues("row") }
                    assertContentEquals(sorted, chunkedSorted, "sorted $what")
                    // some larger than the rows of a group in a chunk: the rows taken in the chunks before count
                    for (n in listOf(0, 1, 2, 5, 30, 150)) {
                        val (head, chunkedHead) = both { group().head(n).toColumnStore().readValues("row") }
                        assertContentEquals(head, chunkedHead, "head($n) of $what")
                    }
                    val (first, chunkedFirst) = both { group().first().toColumnStore().readValues("row") }
                    assertContentEquals(first, chunkedFirst, "first of $what")
                }
            }
        }
    }

    @Test
    fun headAfterASortPicksTheSortedRows() {
        // head(n) after a sort by one column of numbers picks the rows without sorting the groups: as the groups sorted
        // (concat), each group's first n; nulls, NaN, -0.0, ties, views, several keys, in chunks and not
        val df = frameOf(3_000)
        val orders: List<Pair<String, (GroupBy<String>) -> GroupBy<String>>> = listOf(
            "v (nulls)" to { g -> g.sortBy("v") },
            "v desc" to { g -> g.sortByDescending("v") },
            "w desc (NaN)" to { g -> g.sortByDescending("w") },
            "double (ties, -0.0, NaN)" to { g -> g.sortBy("double") },
            "i nulls first" to { g -> g.sortBy { "i".nullsFirst() } },
            "i desc" to { g -> g.sortByDescending("i") },
            "narrowNulls desc nulls first (ties)" to { g -> g.sortBy { "narrowNulls".desc().nullsFirst() } },
            "l desc" to { g -> g.sortByDescending("l") },
            "long (ties)" to { g -> g.sortBy("long") },
        )
        for (forced in listOf(false, true)) {
            ParallelGroups.forced = forced
            for (view in views(df)) {
                for (keys in listOf(listOf("dict"), listOf("wideDict"), listOf("narrow", "dictNulls"), listOf("bool"))) {
                    for ((name, order) in orders) {
                        val sorted = order(view.groupBy(*keys.toTypedArray()))
                        val all = sorted.concat().toColumnStore()
                        val groupOf = all.groups(keys).codes
                        val rows = all.readValues("row")
                        for (n in listOf(0, 1, 2, 3, 16)) {
                            val taken = IntArray(groupOf.size + 1)
                            val expected = rows.filterIndexed { i, _ -> ++taken[groupOf[i]] <= n }
                            val what = "head($n) of $name by $keys (${view::class.simpleName}, forced $forced)"
                            assertEquals<List<Any?>>(expected, sorted.head(n).toColumnStore().readValues("row").toList(), what)
                        }
                    }
                }
            }
        }
        ParallelGroups.forced = false
    }

    @Test
    fun knownGroupsAsCoded() {
        // small enough for a browser (one thread there: a page busy for 30 s is disconnected)
        val df = frameOf(3_000)
        for (forced in listOf(false, true)) {
            ParallelGroups.forced = forced
            for (view in views(df)) {
                for (keys in listOf(listOf("dict"), listOf("wideDict"), listOf("narrow", "dictNulls"))) {
                    val k = keys.toTypedArray()
                    for (sorted in listOf(view.groupBy(*k).sortByDescending("v"), view.groupBy(*k).sortBy { "tie".asc() and "dictNulls".desc() })) {
                        // the same rows, grouped afresh: their groups coded from their values
                        val copy = sorted.concat().toColumnStore().groupBy(*k)
                        val what = "$keys (${view::class.simpleName}, forced $forced)"
                        fun rows(d: DataFrame<*, String, *>) = d.toColumnStore().readValues("row")
                        assertContentEquals(rows(copy.concat()), rows(sorted.concat()), "concat by $what")
                        for (n in listOf(1, 2, 30)) assertContentEquals(rows(copy.head(n)), rows(sorted.head(n)), "head($n) by $what")
                        assertContentEquals(rows(copy.first()), rows(sorted.first()), "first by $what")
                        assertContentEquals(rows(copy.last()), rows(sorted.last()), "last by $what")
                        assertContentEquals(rows(copy.maxBy("i")), rows(sorted.maxBy("i")), "maxBy by $what")
                        assertContentEquals(rows(copy.sortByCount().first()), rows(sorted.sortByCount().first()), "sortByCount by $what")
                        assertContentEquals(copy.cumSum("v", "c").toColumnStore().readValues("c"), sorted.cumSum("v", "c").toColumnStore().readValues("c"), "cumSum by $what")
                        assertEquals(copy.groups().map { it.rowCount }, sorted.groups().map { it.rowCount }, "groups by $what")
                    }
                }
            }
        }
    }

    @Test
    fun knownGroupsFollowChanges() {
        val live = LiveFrame(listOf("g" to String::class, "v" to Double::class, "row" to Int::class))
        live.append(*Array(300) { listOf("g${it % 7}", (it * 37 % 101).toDouble(), it) })
        for (forced in listOf(false, true)) {
            ParallelGroups.forced = forced
            val sorted = live.groupBy("g").sortByDescending("v")
            val head = sorted.head(2)
            val first = sorted.first()
            // as computed afresh on the rows as they are now, sorted, copied and grouped again (no groups known)
            fun check(what: String) {
                val snapshot = live.toColumnStore().groupBy("g").sortByDescending("v").concat().toColumnStore().groupBy("g")
                assertContentEquals(snapshot.head(2).toColumnStore().readValues("row"), head.toColumnStore().readValues("row"), "head $what (forced $forced)")
                assertContentEquals(snapshot.first().toColumnStore().readValues("row"), first.toColumnStore().readValues("row"), "first $what (forced $forced)")
            }
            check("at first")
            live[live.rowIndex.getKey(5), "v"] = 1000.0 + live.rowCount
            check("after a new largest value")
            live[live.rowIndex.getKey(8), "g"] = "new"
            check("after a new group")
            live.append(listOf("g3", 5000.0 + live.rowCount, live.rowCount + 1000), listOf("g9", -1.0, live.rowCount + 2000))
            check("after rows appended")
            live.removeFirst(40)
            check("after rows removed")
        }
    }
}
