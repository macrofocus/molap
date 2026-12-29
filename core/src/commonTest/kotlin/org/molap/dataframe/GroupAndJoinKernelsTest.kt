/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.IntegerRangeUniqueIndex
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The kernels added for the db-benchmark (benchmark/db-benchmark) give what a plain computation gives: the
 * correlation of two columns per group, the first rows of each group, the minimum and maximum of integers per group
 * (unboxed), and joins on keys of integers (unboxed: a dense range of keys, keys spread wide, an Int key joined with a
 * Long one, nulls on either side), against the joins of the same keys held as strings.
 */
class GroupAndJoinKernelsTest {
    private val random = Random(23)

    private fun frame(vararg columns: Pair<String, DataColumn<*>>): ColumnStoreDataFrame<Int, String> =
        ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, columns[0].second.size - 1), columns.toList())

    private fun ints(n: Int, bound: Int, nullEvery: Int = 0): IntColumn {
        val values = IntArray(n) { random.nextInt(bound) }
        return IntColumn(values, if (nullEvery > 0) NullMask.of(n) { it % nullEvery == nullEvery - 1 } else null)
    }

    private fun doubles(n: Int, nullEvery: Int = 0): DoubleColumn {
        val values = DoubleArray(n) { random.nextDouble() * 10 }
        return DoubleColumn(values, if (nullEvery > 0) NullMask.of(n) { it % nullEvery == nullEvery - 1 } else null)
    }

    private fun pearson(x: List<Double>, y: List<Double>): Double {
        if (x.size < 2) return Double.NaN
        val mx = x.average()
        val my = y.average()
        var sxy = 0.0; var sxx = 0.0; var syy = 0.0
        for (i in x.indices) {
            sxy += (x[i] - mx) * (y[i] - my); sxx += (x[i] - mx) * (x[i] - mx); syy += (y[i] - my) * (y[i] - my)
        }
        return sxy / sqrt(sxx * syy)
    }

    @Test
    fun correlationPerGroup() {
        val n = 5000
        // groups of every size, some of a single row; a column constant in group 0
        val g = IntColumn(IntArray(n) { if (it < 7) 0 else if (it == 7) 1 else 2 + random.nextInt(300) })
        val x = doubles(n, nullEvery = 13)
        val y = DoubleColumn(DoubleArray(n) { if (it < 7) 1.0 else random.nextDouble() * 5 + it % 3 }, NullMask.of(n) { it % 17 == 3 })
        val df = frame("g" to g, "x" to x, "y" to y)
        val result = df.groupBy("g").aggregate { corr("x", "y", into = "r") }.toColumnStore()
        val keys = result.readValues("g")
        val r = result.readValues("r")
        for (row in keys.indices) {
            val key = keys[row] as Int
            val xs = ArrayList<Double>()
            val ys = ArrayList<Double>()
            for (i in 0 until n) if (g.values[i] == key && !x.isNull(i) && !y.isNull(i)) { xs.add(x.values[i]); ys.add(y.values[i]) }
            val expected = pearson(xs, ys)
            val actual = r[row] as Double
            if (expected.isNaN()) assertTrue(actual.isNaN(), "group $key: $actual") else assertEquals(expected, actual, 1e-12, "group $key")
        }
        // a single row and a constant column: NaN
        assertTrue((r[keys.indexOf(0)] as Double).isNaN())
        assertTrue((r[keys.indexOf(1)] as Double).isNaN())
    }

    @Test
    fun firstRowsOfEachGroup() {
        val n = 3000
        val df = frame("g" to ints(n, 40), "v" to doubles(n, nullEvery = 11))
        for (k in listOf(0, 1, 2, 5, 1000)) {
            val head = df.groupBy("g").head(k).toColumnStore()
            val taken = HashMap<Int, Int>()
            val expected = (0 until n).filter { i -> val key = df.getValueAt(i, "g") as Int; (taken[key] ?: 0).let { if (it < k) { taken[key] = it + 1; true } else false } }
            assertEquals(expected.map { df.getValueAt(it, "v") }, head.readValues("v").toList(), "head($k)")
        }
        // after a sort within the groups: the two largest of each group, nulls last
        val top = df.groupBy("g").sortByDescending("v").head(2).toColumnStore()
        val byGroup = top.readValues("g").zip(top.readValues("v")).groupBy({ it.first as Int }, { it.second as Double? })
        for ((key, values) in byGroup) {
            val all = (0 until n).filter { df.getValueAt(it, "g") == key }.map { df.getValueAt(it, "v") as Double? }
            val expected = all.filterNotNull().sortedDescending().take(2).let { it + List(minOf(2, all.size) - it.size) { null } }
            assertEquals(expected, values, "group $key")
        }
    }

    @Test
    fun minimumAndMaximumOfIntegers() {
        val n = 4000
        val df = frame("g" to ints(n, 50), "a" to ints(n, 1000, nullEvery = 7), "b" to LongColumn(LongArray(n) { random.nextLong(-1_000_000_000_000, 1_000_000_000_000) }))
        // a group of nulls only
        val nulls = frame("g" to IntColumn(intArrayOf(1, 1, 2)), "a" to IntColumn(intArrayOf(5, 0, 0), NullMask.of(3) { it > 0 }))
        for (source in listOf(df, nulls)) {
            val result = source.groupBy("g").aggregate { min("a", into = "min"); max("a", into = "max") }.toColumnStore()
            assertEquals(Int::class, result.getColumnClass("min"))
            for (row in 0 until result.rowCount) {
                val key = result.getValueAt(row, "g")
                val values = (0 until source.rowCount).filter { source.getValueAt(it, "g") == key }.mapNotNull { source.getValueAt(it, "a") as Int? }
                assertEquals(values.minOrNull(), result.getValueAt(row, "min"), "min of $key")
                assertEquals(values.maxOrNull(), result.getValueAt(row, "max"), "max of $key")
            }
        }
        val longs = df.groupBy("g").aggregate { min("b", into = "min"); max("b", into = "max") }.toColumnStore()
        assertEquals(Long::class, longs.getColumnClass("max"))
        for (row in 0 until longs.rowCount) {
            val key = longs.getValueAt(row, "g")
            val values = (0 until n).filter { df.getValueAt(it, "g") == key }.map { df.getValueAt(it, "b") as Long }
            assertEquals(values.min(), longs.getValueAt(row, "min"))
            assertEquals(values.max(), longs.getValueAt(row, "max"))
        }
    }

    /** The rows of a join as lists of their values, in their order. */
    private fun rows(df: DataFrame<*, String, *>): List<List<Any?>> {
        val cs = df.toColumnStore()
        return (0 until cs.rowCount).map { r -> cs.columns().map { cs.getValueAt(r, it) } }
    }

    /** The integers of the [column] (Int or Long) as strings, a dictionary: the join of strings is the reference. */
    private fun asStrings(df: ColumnStoreDataFrame<Int, String>, column: String): ColumnStoreDataFrame<Int, String> =
        frame(*df.columns().map { c ->
            c to if (c == column) dataColumnOf(String::class, df.readValues(c).map { it?.toString() }) else df.columnSlice(c)!!.toDataColumn()
        }.toTypedArray())

    @Test
    fun joinsOnIntegers() {
        val n = 3000
        for ((name, bound) in listOf("dense" to 500, "spread" to Int.MAX_VALUE)) {
            val leftKeys = if (bound == Int.MAX_VALUE) {
                val pool = IntArray(400) { random.nextInt() }
                IntColumn(IntArray(n) { pool[random.nextInt(pool.size)] }, NullMask.of(n) { it % 19 == 0 })
            } else ints(n, bound, nullEvery = 19)
            val left = frame("k" to leftKeys, "v1" to doubles(n))
            val m = 700
            // the right keys a Long column, with repeated keys and nulls
            val rightKeys = LongColumn(LongArray(m) { leftKeys.values[random.nextInt(n)].toLong() + if (it % 5 == 0) 1 else 0 }, NullMask.of(m) { it % 23 == 0 })
            val right = frame("k" to rightKeys, "v2" to doubles(m))
            val leftText = asStrings(left, "k")
            val rightText = asStrings(right, "k")
            fun numbers(rows: List<List<Any?>>) = rows.map { row -> row.map { if (it is String) it.toLong() else if (it is Int) it.toLong() else it } }
            assertEquals(numbers(rows(leftText.innerJoin(rightText, "k"))), numbers(rows(left.innerJoin(right, "k"))), "$name inner")
            assertEquals(numbers(rows(leftText.leftJoin(rightText, "k"))), numbers(rows(left.leftJoin(right, "k"))), "$name left")
            assertEquals(numbers(rows(leftText.fullJoin(rightText, "k"))), numbers(rows(left.fullJoin(right, "k"))), "$name full")
        }
        // keys at both ends of Long: the range overflows, matched by hashing
        val extremes = frame("k" to LongColumn(longArrayOf(Long.MIN_VALUE, Long.MAX_VALUE, 0)), "a" to IntColumn(intArrayOf(1, 2, 3)))
        val other = frame("k" to LongColumn(longArrayOf(Long.MAX_VALUE, Long.MIN_VALUE)), "b" to IntColumn(intArrayOf(20, 10)))
        assertEquals(listOf(listOf<Any?>(Long.MIN_VALUE, 1, 10), listOf<Any?>(Long.MAX_VALUE, 2, 20)), rows(extremes.innerJoin(other, "k")))
    }

    /**
     * Keys of numbers of every two classes match where they are exactly of the same value, as each row of the one compared
     * with each of the other: one key and two, held unboxed, boxed or in a dictionary, in one piece and in chunks.
     */
    @Test
    fun joinsOnNumbersOfSeveralClasses() {
        val big = 9007199254740993L // 2^53 + 1, which no Double holds
        val whole = listOf(0, 1, 2, 3, null, 7, -4)
        val columns = mapOf<String, DataColumn<*>>(
            "Int" to dataColumnOf(Int::class, whole),
            "Short" to dataColumnOf(Short::class, whole.map { it?.toShort() }),
            "Long" to dataColumnOf(Long::class, listOf(1L, null, 2L, 3_000_000_000L, big, big - 1, Long.MIN_VALUE, Long.MAX_VALUE, 1L)),
            "Double" to dataColumnOf(Double::class, listOf(1.0, 2.5, null, 3e9, 9007199254740992.0, -9223372036854775808.0, 9223372036854775808.0, Double.NaN, -0.0, 1.0, 0.1)),
            "Float" to dataColumnOf(Float::class, listOf(1f, 2.5f, null, 3e9f, 0.1f, 7f)),
            "Number" to dataColumnOf(Number::class, listOf(1, 1L, 1.0, 2.5, null, big, 3_000_000_000L)),
            "Any" to dataColumnOf(Any::class, listOf(1, "1", 1L, 2.5, null, 3e9, true, 7)),
            "Dictionary" to DictionaryColumn(intArrayOf(0, 1, 2, -1, 3, 0), listOf<Any?>(1, 2.5, 3_000_000_000L, "x"), Any::class),
            "Repeated" to DictionaryColumn(intArrayOf(0, 1, 2, -1, 0), listOf<Any?>(1, 1.0, 2L), Any::class),
        )
        // the value of a number exactly, its class put aside; another value as it is
        fun of(value: Any?): Any? = exactly(value)
        fun check(l: String, r: String) {
            val left = columns.getValue(l)
            val right = columns.getValue(r)
            fun side(column: DataColumn<*>, row: String) =
                frame("k" to column, "same" to IntColumn(IntArray(column.size) { 5 }), row to IntColumn(IntArray(column.size) { it }))
            val a = side(left, "i")
            val b = side(right, "j")
            val pairs = (0 until left.size).flatMap { i -> (0 until right.size).filter { j -> left[i] != null && right[j] != null && of(left[i]) == of(right[j]) }.map { j -> i to j } }
            fun pairsOf(join: DataFrame<Int, String, Any?>) = join.readValues("i").toList().zip(join.readValues("j").toList())
            assertEquals<List<Pair<Any?, Any?>>>(pairs, pairsOf(a.innerJoin(b.select("k", "j"), "k")), "$l x $r")
            assertEquals<List<Pair<Any?, Any?>>>(pairs, pairsOf(a.innerJoin(b, "k", "same")), "$l x $r, two keys")
            assertEquals(pairs.map { it.first }.distinct(), a.filterJoin(b, "k").readValues("i").toList(), "$l x $r, semi")
            // every row of both, the keys as they were on their side: read one by one and as a column
            val full = a.fullJoin(b.select("k", "j"), "k")
            val expected = full.readValues("i").toList().zip(full.readValues("j").toList()).map { (i, j) -> of(if (i != null) left[(i as Number).toInt()] else right[(j as Number).toInt()]) }
            assertEquals(expected, (0 until full.rowCount).map { of(full.getValueAt(it, "k")) }, "$l x $r, keys")
            if (left.type in ColumnSlice.NUMERIC && right.type in ColumnSlice.NUMERIC) assertEquals(expected, full.toColumnStore().readValues("k").map { of(it) }, "$l x $r, keys copied")
        }
        for (l in columns.keys) for (r in columns.keys) if (l != r || l in setOf("Number", "Any", "Dictionary", "Repeated")) {
            check(l, r)
            ParallelGroups.forced = true
            try { check(l, r) } finally { ParallelGroups.forced = false }
        }
    }

    /** The keys of an outer join are of a class that holds those of both sides. */
    @Test
    fun classOfTheKeysOfOuterJoins() {
        val ints = frame("k" to intColumnOf(1, 2), "a" to intColumnOf(1, 2))
        val longs = frame("k" to longColumnOf(1L, 1234567890123456781L), "b" to intColumnOf(1, 2))
        val doubles = frame("k" to doubleColumnOf(1.0, 2.5), "c" to intColumnOf(1, 2))
        assertEquals(Long::class, ints.fullJoin(longs, "k").getColumnClass("k"))
        assertEquals(listOf<Any?>(1L, 2L, 1234567890123456781L), ints.fullJoin(longs, "k").toColumnStore().readValues("k").toList())
        assertEquals(listOf<Any?>(1L, 1234567890123456781L), ints.rightJoin(longs, "k").toColumnStore().readValues("k").toList())
        assertEquals(Double::class, ints.fullJoin(doubles, "k").getColumnClass("k"))
        assertEquals(listOf<Any?>(1.0, 2.0, 2.5), ints.fullJoin(doubles, "k").toColumnStore().readValues("k").toList())
        assertEquals(Number::class, longs.fullJoin(doubles, "k").getColumnClass("k"))
        assertEquals(listOf<Any?>(1L, 1234567890123456781L, 2.5), longs.fullJoin(doubles, "k").toColumnStore().readValues("k").toList())
        // of the left alone, or of one class: as they are
        assertEquals(Int::class, ints.leftJoin(longs, "k").getColumnClass("k"))
        assertEquals(Int::class, ints.fullJoin(ints.rename("a" to "d"), "k").getColumnClass("k"))
    }
}
