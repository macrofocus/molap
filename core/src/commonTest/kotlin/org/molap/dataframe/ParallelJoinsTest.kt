/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.IntegerRangeUniqueIndex
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * The joins in chunks of rows (parallelJoins.kt) give what the sequential ones give: the same rows in the same order
 * with the same values, for every type of join, keys of every kind (integers of a narrow and of a wide range, longs,
 * strings in a dictionary and not, several columns), nulls among the keys, keys repeated on the right, views whose rows
 * are not those of their columns, semi and anti joins and joins on inequalities. The chunked kernels are forced at every
 * size (as they run on JS and Wasm: one chunk after the other). The pairs of rows are also checked against those
 * computed in the test from the values of the keys, as the sequential path shares the kernels of the chunked one.
 */
class ParallelJoinsTest {
    private val random = Random(11)

    @AfterTest
    fun reset() {
        ParallelGroups.forced = false
    }

    private fun frame(vararg columns: Pair<String, DataColumn<*>>): ColumnStoreDataFrame<Int, String> =
        ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, columns[0].second.size - 1), columns.toList())

    private fun nulls(n: Int, every: Int): NullMask? = if (every > 0) NullMask.of(n) { random.nextInt(every) == 0 } else null

    /** A side of a join: its keys drawn from [distinct] values (repeated, some missing from the other side). */
    private fun side(n: Int, distinct: Int, prefix: String, nullEvery: Int): ColumnStoreDataFrame<Int, String> {
        val narrow = IntArray(n) { random.nextInt(distinct) }
        return frame(
            "narrow" to IntColumn(narrow, nulls(n, nullEvery)),
            "wide" to IntColumn(IntArray(n) { narrow[it] * 1_000_003 - 7 }, nulls(n, nullEvery)),
            "long" to LongColumn(LongArray(n) { narrow[it] * 9_000_000_000L }),
            "dict" to DictionaryColumn(IntArray(n) { if (random.nextInt(maxOf(nullEvery, 1)) == 0 && nullEvery > 0) -1 else narrow[it] }, List(distinct) { "k$it" }, String::class),
            "text" to DictionaryColumn(IntArray(n) { narrow[it] % 13 }, List(13) { "t$it" }, String::class),
            "$prefix row" to IntColumn(IntArray(n) { it }),
            "$prefix label" to ObjectColumn<String>(Array(n) { if (random.nextInt(8) == 0) null else "l$it" }, String::class),
            "$prefix v" to DoubleColumn(DoubleArray(n) { random.nextDouble() }, nulls(n, 7)),
        )
    }

    private fun <T> both(block: () -> T): Pair<T, T> {
        ParallelGroups.forced = false
        val sequential = block()
        ParallelGroups.forced = true
        val chunked = block()
        ParallelGroups.forced = false
        return sequential to chunked
    }

    private fun assertSame(expected: DataFrame<*, String, *>, actual: DataFrame<*, String, *>, what: String) {
        assertEquals(expected.columns().toList(), actual.columns().toList(), "columns of $what")
        assertEquals(expected.rowCount, actual.rowCount, "rows of $what")
        val e = expected.toColumnStore()
        val a = actual.toColumnStore()
        for (column in e.columns()) assertContentEquals(e.readValues(column), a.readValues(column), "$column of $what")
    }

    /**
     * The pairs of the values of "left row" and "right row" a join of the [type] on the columns [on] gives: each left
     * row (in order) with the right rows of the same keys (in order; a null key matching none), alone if none and the
     * type keeps it; then the right rows no left row matched, if the type keeps them.
     */
    private fun expectedPairs(left: DataFrame<*, String, *>, right: DataFrame<*, String, *>, on: List<String>, type: JoinType): List<Pair<Any?, Any?>> {
        val l = left.toColumnStore()
        val r = right.toColumnStore()
        val leftKeys = on.map { l.readValues(it) }
        val rightKeys = on.map { r.readValues(it) }
        val leftIds = l.readValues("left row")
        val rightIds = r.readValues("right row")
        val byKey = LinkedHashMap<List<Any?>, MutableList<Int>>()
        for (j in 0 until r.rowCount) {
            val key = rightKeys.map { it[j] }
            if (key.any { it == null }) continue
            byKey.getOrPut(key) { ArrayList() }.add(j)
        }
        val pairs = ArrayList<Pair<Any?, Any?>>()
        val matched = BooleanArray(r.rowCount)
        for (i in 0 until l.rowCount) {
            val key = leftKeys.map { it[i] }
            val matches = if (key.any { it == null }) emptyList() else byKey[key].orEmpty()
            if (matches.isEmpty()) {
                if (type == JoinType.LEFT || type == JoinType.FULL) pairs.add(leftIds[i] to null)
            } else {
                for (j in matches) { pairs.add(leftIds[i] to rightIds[j]); matched[j] = true }
            }
        }
        if (type == JoinType.RIGHT || type == JoinType.FULL) for (j in matched.indices) if (!matched[j]) pairs.add(null to rightIds[j])
        return pairs
    }

    @Test
    fun sameJoins() {
        for ((n, m) in listOf(1 to 1, 7 to 3, 2000 to 50, 3000 to 3000)) {
            val left = side(n, maxOf(1, m / 2 + 5), "left", nullEvery = 9)
            val right = side(m, maxOf(1, m / 2 + 5), "right", nullEvery = 11).remove("narrow", "wide", "long", "dict", "text")
                .let { r -> r.hconcat(side(m, maxOf(1, m / 2 + 5), "x", nullEvery = 11).select("narrow", "wide", "long", "dict", "text")) }
            val views = listOf<Pair<String, DataFrame<*, String, *>>>(
                "frame" to left,
                "filtered" to left.filterRows { d -> (0 until d.rowCount).filter { it % 4 != 2 }.toIntArray() },
                "sorted" to left.sortBy("left v"),
            )
            for ((name, l) in views) {
                for (on in listOf(listOf("narrow"), listOf("wide"), listOf("long"), listOf("dict"), listOf("text"), listOf("narrow", "text"))) {
                    for (type in JoinType.entries) {
                        val (sequential, chunked) = both { l.join(right, type, onCollision = { "right $it" }) { for (c in on) c match c }.toColumnStore() }
                        val what = "$type join of $n by $m on $on ($name)"
                        assertSame(sequential, chunked, what)
                        // the pairs of rows as computed here, by the values of the keys
                        val expected = expectedPairs(l, right, on, type)
                        val leftRows = chunked.readValues("left row").toList()
                        val rightRows = chunked.readValues("right row").toList()
                        assertEquals(expected, leftRows.zip(rightRows), "pairs of $what")
                    }
                    val (semi, chunkedSemi) = both { l.filterJoin(right, *on.toTypedArray()).toColumnStore() }
                    assertSame(semi, chunkedSemi, "semi join of $n by $m on $on ($name)")
                    val (anti, chunkedAnti) = both { l.excludeJoin(right, *on.toTypedArray()).toColumnStore() }
                    assertSame(anti, chunkedAnti, "anti join of $n by $m on $on ($name)")
                }
                val (where, chunkedWhere) = both {
                    l.joinWhere(right, JoinType.LEFT, onCollision = { "right $it" }) { "text" eq "text"; "left v" lt "right v" }.toColumnStore()
                }
                assertSame(where, chunkedWhere, "joinWhere of $n by $m ($name)")
            }
        }
    }

    @Test
    fun keysOfOneRightRow() {
        // each key of one row on the right (the key of a table), in any order, some missing: matched where it is in the
        // range of the keys; keys out of the range by the whole width of an int, nulls, views; then a key of two rows
        for (min in listOf(0, -500, Int.MIN_VALUE, Int.MAX_VALUE - 1100)) {
            val keys = (0 until 1100).filter { it % 11 != 3 }.shuffled(random).map { min + it }
            val others = listOf(Int.MIN_VALUE, Int.MAX_VALUE, min + 3, 0, -1)
            val left = frame(
                "k" to IntColumn(IntArray(3000) { if (random.nextInt(10) == 0) others.random(random) else min + random.nextInt(1100) }, nulls(3000, 15)),
                "whole" to IntColumn(IntArray(3000) { keys[random.nextInt(keys.size)] }),
                "left row" to IntColumn(IntArray(3000) { it }),
            )
            for (repeated in listOf(false, true)) {
                val all = if (repeated) keys + keys[7] else keys
                val right = frame(
                    "k" to IntColumn(all.toIntArray()), "whole" to IntColumn(all.toIntArray()), "right row" to IntColumn(IntArray(all.size) { it }),
                    "label" to ObjectColumn<String>(Array(all.size) { "r$it" }, String::class),
                )
                val slices = left.columnSlice("whole")!! to right.columnSlice("whole")!!
                assertEquals(repeated, uniqueJoinHeads(slices.first, slices.second) == null, "keys from $min, repeated $repeated")
                for ((name, l) in listOf("frame" to left, "sorted" to left.sortBy("k"), "filtered" to left.filterRows { d -> (0 until d.rowCount step 3).toList().toIntArray() })) {
                    for (on in listOf("k", "whole")) for (type in JoinType.entries) {
                        val r = right.select(on, "right row", "label")
                        val (sequential, chunked) = both { l.select(on, "left row").join(r, type) { on match on }.toColumnStore() }
                        val what = "$type join on $on from $min ($name, repeated $repeated)"
                        assertSame(sequential, chunked, what)
                        assertEquals(expectedPairs(l, r, listOf(on), type), chunked.readValues("left row").toList().zip(chunked.readValues("right row").toList()), "pairs of $what")
                    }
                }
            }
        }
    }
}
