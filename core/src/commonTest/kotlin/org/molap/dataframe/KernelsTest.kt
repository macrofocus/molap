/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The kernels that replaced slower code give the same results, to the bit, as the code they replaced (kept here as
 * the reference): the median and percentiles by selection rather than a sort, describe from a radix sort of keys,
 * computed columns without boxing, conversions with the masks of the columns, gather into doubles, the statistics of
 * rows a column at a time, updates of doubles; and the range joins give what the nested loop of joinWith gives.
 * Over nulls, NaN, -0.0 and 0.0, ties, empty frames and views whose rows are addresses in their source.
 */
class KernelsTest {
    private val random = Random(11)

    /** Equal as boxed doubles are: the same bits (NaN equal to NaN, -0.0 not to 0.0). */
    private fun assertSameBits(expected: Double?, actual: Double?, message: String? = null) {
        assertEquals(expected, actual, message)
        if (expected != null && actual != null) assertEquals(expected.toBits(), actual.toBits(), message)
    }

    private fun sortedMedian(values: DoubleArray): Double? {
        if (values.isEmpty()) return null
        val s = values.copyOf().also { it.sort() }
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
    }

    private fun tricky(n: Int, distinct: Int = 0): DoubleArray = DoubleArray(n) {
        when (random.nextInt(12)) {
            0 -> Double.NaN
            1 -> -0.0
            2 -> 0.0
            3 -> Double.NEGATIVE_INFINITY
            4 -> Double.POSITIVE_INFINITY
            else -> if (distinct > 0) random.nextInt(distinct).toDouble() - distinct / 2 else random.nextDouble() * 200 - 100
        }
    }

    @Test
    fun selectionAsTheSortedValues() {
        // past 32768 values, from a sample first
        for (n in listOf(1, 2, 3, 15, 16, 17, 31, 64, 100, 1000, 5001, 40_000, 70_001)) {
            for (distinct in listOf(0, 1, 2, 3, 50)) {
                val values = tricky(n, distinct)
                assertSameBits(sortedMedian(values), medianOf(values.copyOf()), "median of $n ($distinct distinct)")
                val sorted = values.copyOf().also { it.sort() }
                for (p in listOf(0.0, 1.0, 25.0, 33.3, 50.0, 75.0, 99.9, 100.0)) {
                    assertSameBits(percentileOfSorted(sorted, p), percentileOf(values.copyOf(), 0, n, p), "percentile $p of $n ($distinct distinct)")
                }
                for (k in listOf(0, n / 3, n / 2, n - 1)) {
                    val work = values.copyOf()
                    assertSameBits(sorted[k], selectKth(work, 0, n, k), "rank $k of $n")
                }
            }
        }
        assertNull(medianOf(DoubleArray(0)))
        assertNull(percentileOf(DoubleArray(0), 0, 0, 50.0))
        // all NaN, all zeros of both signs, a sub-range
        assertSameBits(Double.NaN, medianOf(DoubleArray(5) { Double.NaN }))
        assertSameBits(-0.0, medianOf(doubleArrayOf(0.0, -0.0, -0.0, 0.0, -0.0)))
        assertSameBits(0.0, medianOf(doubleArrayOf(0.0, -0.0, 0.0, 0.0, -0.0)))
        assertSameBits(0.0, medianOf(doubleArrayOf(0.0, -0.0, 0.0, -0.0)))
        val ranged = doubleArrayOf(9.0, 3.0, 1.0, 2.0, -9.0)
        assertSameBits(2.0, medianOf(ranged, 1, 4))
        assertEquals(9.0, ranged[0])
        assertEquals(-9.0, ranged[4])
        // many equal values and sorted or reversed input (the pivots of quickselect at their worst), small and sampled
        for (size in listOf(10_000, 100_000)) {
            for (values in listOf(DoubleArray(size) { 7.0 }, DoubleArray(size) { it.toDouble() }, DoubleArray(size) { -it.toDouble() },
                DoubleArray(size) { (it % 2).toDouble() }, DoubleArray(size) { if (it < size / 2) -0.0 else 0.0 },
                DoubleArray(size) { if (it % 3 == 0) Double.NaN else it.toDouble() }, DoubleArray(size) { if (it > 10) Double.NaN else 1.0 })) {
                assertSameBits(sortedMedian(values), medianOf(values.copyOf()))
                val sorted = values.copyOf().also { it.sort() }
                for (p in listOf(0.0, 49.999, 50.0, 99.0, 100.0)) assertSameBits(percentileOfSorted(sorted, p), percentileOf(values.copyOf(), 0, size, p))
            }
        }
    }

    private fun frame(n: Int): ColumnStoreDataFrame<Int, String> {
        val doubles = tricky(n, 0)
        val ints = IntArray(n) { random.nextInt(5) - 2 }
        val longs = LongArray(n) { random.nextLong(-3, 3) * 1_000_000_000_000L }
        val nulls = BooleanArray(n) { random.nextInt(7) == 0 }
        val strings = List(n) { if (random.nextInt(6) == 0) null else "s${random.nextInt(4)}" }
        return columnStoreOf(
            "d" to DoubleColumn(doubles, NullMask.of(n) { nulls[it] }),
            "dense" to DoubleColumn(DoubleArray(n) { random.nextInt(3).toDouble() - 1.0 }),
            "i" to IntColumn(ints, NullMask.of(n) { nulls[(it + 1) % n] }),
            "l" to LongColumn(longs, NullMask.of(n) { nulls[(it + 2) % n] }),
            "s" to dataColumnOf(String::class, strings),
            "o" to ObjectColumn<Any?>(Array(n) { if (it % 5 == 0) null else if (it % 2 == 0) it else it * 0.5 }, Number::class),
        )
    }

    /** A view of the frame whose rows are addresses in it: sorted by a column, every other row. */
    private fun views(df: ColumnStoreDataFrame<Int, String>): List<DataFrame<*, String, *>> =
        listOf(df, df.sortBy(if (df.columnIndex.contains("dense")) "dense" else df.columns().first()), df.filterRows { d -> IntArray(d.rowCount / 2) { it * 2 } }, df.filterRows { IntArray(0) })

    @Test
    fun medianPercentileAndGroupsAsSorted() {
        for (n in listOf(0, 1, 7, 100, 1001)) {
            for (df in views(frame(n))) {
                for (column in listOf("d", "dense", "i", "l", "o")) {
                    val numbers = df.readValues(column).filterIsInstance<Number>().map { it.toDouble() }.toDoubleArray()
                    assertSameBits(sortedMedian(numbers), df.median(column), "median of $column, $n rows")
                    val (values, nulls) = df.doublesOf(column)
                    val kept = values.filterIndexed { i, _ -> nulls == null || !nulls[i] }.toDoubleArray().also { it.sort() }
                    for (p in listOf(0.0, 10.0, 50.0, 90.0, 100.0)) {
                        assertSameBits(percentileOfSorted(kept, p), df.percentile(column, p), "percentile $p of $column, $n rows")
                    }
                }
                if (df.rowCount == 0) continue
                val grouped = df.groupBy("s").aggregate { median("d", "median"); percentile("i", 75.0, "p75"); median("o", "omedian") }
                val keys = df.readValues("s")
                for (r in 0 until grouped.rowCount) {
                    val key = grouped.getValueAt(r, "s")
                    fun numbersOf(column: String) = df.readValues(column).filterIndexed { i, _ -> keys[i] == key }.filterIsInstance<Number>().map { it.toDouble() }.toDoubleArray()
                    assertSameBits(sortedMedian(numbersOf("d")), grouped.getValueAt(r, "median") as Double?)
                    assertSameBits(sortedMedian(numbersOf("o")), grouped.getValueAt(r, "omedian") as Double?)
                    val ints = numbersOf("i").also { it.sort() }
                    assertSameBits(percentileOfSorted(ints, 75.0), grouped.getValueAt(r, "p75") as Double?)
                }
            }
        }
    }

    /** describe as it was: the groups of every column, a sort of the doubles of the numeric ones. */
    private fun <C> DataFrame<*, C, *>.describeAsBefore(): List<List<Any?>> = columns().map { column ->
        val groups = groups(listOf(column))
        val counts = IntArray(groups.count)
        for (g in groups.codes) counts[g]++
        val firsts = columnAt(column, groups.firsts)
        var nulls = 0
        var top: Any? = null
        var freq = 0
        var unique = 0
        for (g in 0 until groups.count) {
            val v = firsts[g]
            if (v == null) { nulls = counts[g]; continue }
            unique++
            if (counts[g] > freq) { top = v; freq = counts[g] }
        }
        val numbers = if (getColumnClass(column) in ColumnSlice.NUMERIC) {
            val (values, missing) = doublesOf(column)
            (if (missing == null) values.copyOf() else values.filterIndexed { i, _ -> !missing[i] }.toDoubleArray()).also { it.sort() }
        } else null
        fun std(values: DoubleArray): Double? {
            if (values.size < 2) return null
            val mean = values.average()
            var squares = 0.0
            for (v in values) squares += (v - mean) * (v - mean)
            return sqrt(squares / (values.size - 1))
        }
        listOf(
            getColumnName(column) ?: column.toString(), getColumnClass(column).simpleName, rowCount - nulls, unique, nulls, top, if (top == null) null else freq,
            numbers?.takeIf { it.isNotEmpty() }?.average(), numbers?.let { std(it) }, numbers?.firstOrNull(),
            numbers?.let { percentileOfSorted(it, 25.0) }, numbers?.let { percentileOfSorted(it, 50.0) }, numbers?.let { percentileOfSorted(it, 75.0) },
            numbers?.lastOrNull(),
        )
    }

    @Test
    fun describeAsBefore() {
        val ties = columnStoreOf(
            // ties for the most frequent: the first to appear wins
            "t" to IntColumn(intArrayOf(3, 1, 1, 3, 2, 2)),
            "u" to DoubleColumn(doubleArrayOf(5.0, 4.0, 3.0, 6.0, 7.0, 8.0)),
            "z" to DoubleColumn(doubleArrayOf(0.0, -0.0, -0.0, 0.0, Double.NaN, Double.NaN)),
            "w" to dataColumnOf(String::class, listOf("b", "a", "a", "b", null, null)),
        )
        val frames = listOf(ties, frame(0), frame(1), frame(5), frame(300), frame(2000))
        for (base in frames) {
            for (df in if (base.rowCount > 1) views(base) else listOf(base)) {
                val expected = df.describeAsBefore()
                val actual = df.describe()
                val names = listOf("name", "type", "count", "unique", "nulls", "top", "freq", "mean", "std", "min", "p25", "median", "p75", "max")
                assertEquals(expected.size, actual.rowCount)
                for (r in expected.indices) {
                    for (c in names.indices) {
                        val e = expected[r][c]
                        val a = actual.getValueAt(r, names[c])
                        assertEquals(e, a, "${names[c]} of ${expected[r][0]} (${df.rowCount} rows)")
                        if (e is Double && a is Double) assertEquals(e.toBits(), a.toBits())
                        if (e != null && a != null) assertEquals(e::class, a::class, "${names[c]} of ${expected[r][0]}")
                    }
                }
            }
        }
        assertEquals(listOf<Any?>(3, 2, 1), ties.describe().let { d -> listOf(d.getValueAt(0, "top"), d.getValueAt(0, "freq"), d.getValueAt(1, "freq")) })
    }

    @Test
    fun columnStatisticsAndComputedColumns() {
        for (df in views(frame(500))) {
            val d = df.readValues("d").map { it as Double? }
            val i = df.readValues("i").map { it as Int? }
            // variance without a copy: the same sums in the same order
            val numbers = d.filterNotNull().toDoubleArray()
            if (numbers.size > 1) {
                val mean = numbers.average()
                var squares = 0.0
                for (v in numbers) squares += (v - mean) * (v - mean)
                assertSameBits(squares / (numbers.size - 1), df.variance("d"))
            }
            // computed columns: as the row lambda, nulls where an input is null
            val computed = df.addComputed("t") { (col("d") * col("i") + 2.0) / (1.0 - col("dense")) - abs(col("i")) % 3.0 + min(col("d"), col("dense")) }
            val alone = df.addComputed("t") { col("d") }
            val constant = df.addComputed("t") { 2.0 * col("dense") - 1.0 }
            val dense = df.readValues("dense").map { it as Double }
            val t = computed.readValues("t")
            val a = alone.readValues("t")
            val k = constant.readValues("t")
            for (r in 0 until df.rowCount) {
                val x = d[r]
                val y = i[r]
                val expected = if (x == null || y == null) null else (x * y + 2.0) / (1.0 - dense[r]) - kotlin.math.abs(y.toDouble()) % 3.0 + minOf(x, dense[r])
                assertSameBits(expected, t[r] as Double?)
                assertSameBits(x, a[r] as Double?)
                assertSameBits(2.0 * dense[r] - 1.0, k[r] as Double?)
            }
            // the array of a column given to the expression is not changed
            val before = (df.columnSlice("dense")!!.column as DoubleColumn).values.copyOf()
            df.addComputed("dense") { col("dense") }.addComputed("x") { col("dense") + 1.0 }.sum("x")
            assertTrue(before.contentEquals((df.columnSlice("dense")!!.column as DoubleColumn).values))
            // conversions: the nulls of the column kept
            val converted = df.convert("i", "l", "d").to<Double>()
            assertEquals(df.readValues("l").map { (it as Long?)?.toDouble() }, converted.readValues("l").toList())
            assertEquals(df.readValues("i").map { (it as Int?)?.toDouble() }, converted.readValues("i").toList())
            assertEquals(df.readValues("d").map { (it as Double?)?.toInt() }, df.convert("d").to<Int>().readValues("d").toList())
        }
    }

    @Test
    fun gatherPromotesNumbersToDoubles() {
        for (df in views(frame(50))) {
            for (dropNulls in listOf(false, true)) {
                val g = df.gather("d", "i", key = "key", value = "v", dropNulls = dropNulls)
                assertEquals(Double::class, g.getColumnClass("v"))
                val expected = ArrayList<Pair<Any?, Double?>>()
                val d = df.readValues("d")
                val i = df.readValues("i")
                for (r in 0 until df.rowCount) {
                    if (!dropNulls || d[r] != null) expected.add("d" to d[r] as Double?)
                    if (!dropNulls || i[r] != null) expected.add("i" to (i[r] as Int?)?.toDouble())
                }
                assertEquals(expected.map { it.first }, g.readValues("key").toList())
                assertEquals(expected.map { it.second }, g.readValues("v").toList())
                assertEquals(expected.size, g.rowCount)
                // the other columns repeated
                assertEquals(df.readValues("s").flatMapIndexed { r, s -> List(listOf(d[r], i[r]).count { !dropNulls || it != null }) { s } }, g.readValues("s").toList())
            }
            // one class: kept; numbers with strings: Any
            assertEquals(Int::class, df.gather("i", key = "key", value = "v").getColumnClass("v"))
            assertEquals(Any::class, df.gather("i", "s", key = "key", value = "v").getColumnClass("v"))
        }
    }

    @Test
    fun rowStatisticsAsTheRowLambdas() {
        for (df in views(frame(300))) {
            val columns = arrayOf("d", "i", "o")
            fun check(kernel: DataFrame<*, String, *>, lambda: DataFrame<*, String, *>) {
                val a = kernel.readValues("r")
                val b = lambda.readValues("r")
                assertEquals(b.size, a.size)
                for (k in a.indices) assertSameBits(b[k] as Double?, a[k] as Double?, "row $k")
                assertEquals(lambda.getColumnClass("r"), kernel.getColumnClass("r"))
            }
            check(df.rowSum("r", *columns), df.add("r") { it.rowSum(*columns) })
            check(df.rowMean("r", *columns), df.add("r") { it.rowMean(*columns) })
            check(df.rowMin("r", *columns), df.add("r") { it.rowMin(*columns) })
            check(df.rowMax("r", *columns), df.add("r") { it.rowMax(*columns) })
            // every numeric column if none named
            val numeric = df.select("d", "dense", "i", "s")
            check(numeric.rowSum("r"), numeric.add("r") { it.rowSum() })
            check(numeric.rowMax("r"), numeric.add("r") { it.rowMax() })
        }
        assertFailsWith<IllegalArgumentException> { frame(3).rowSum("r", "nothing") }
    }

    @Test
    fun updatesOfDoublesAsTheLambdas() {
        for (df in views(frame(400))) {
            for (value in listOf<Double?>(0.0, null, -1.5)) {
                val kernel = df.update("d", "dense").whereDouble { it > 0.25 }.whereDouble { it < 50.0 }.withValue(value)
                val lambda = df.update("d", "dense").where { _, v -> v is Double && v > 0.25 && v < 50.0 }.withValue(value)
                for (column in listOf("d", "dense", "i")) {
                    val a = kernel.readValues(column).toList()
                    val b = lambda.readValues(column).toList()
                    assertEquals(b, a, "$column with $value")
                    assertEquals(lambda.getColumnClass(column), kernel.getColumnClass(column))
                }
            }
            // a column of ints, a where before: through the lambdas, the same
            val ints = df.update("i").whereDouble { it > 0.0 }.withValue(9)
            assertEquals(df.readValues("i").map { if (it is Int && it > 0) 9 else it }, ints.readValues("i").toList())
            val mixed = df.update("d").where { _, v -> v != Double.NaN }.whereDouble { it < 0.0 }.withValue(0.0)
            assertEquals(df.readValues("d").map { if (it is Double && it < 0.0) 0.0 else it }, mixed.readValues("d").toList())
        }
    }

    // -----------------------------------------------------------------------------------------------------------------
    // Joins

    private fun events(n: Int) = columnStoreOf(
        "id" to IntColumn(IntArray(n) { it }),
        "time" to DoubleColumn(DoubleArray(n) { if (it % 11 == 3) Double.NaN else random.nextInt(40).toDouble() / 2 }, NullMask.of(n) { it % 13 == 5 }),
        "kind" to dataColumnOf(String::class, List(n) { if (it % 17 == 0) null else "k${random.nextInt(3)}" }),
        "day" to dataColumnOf(String::class, List(n) { "2026-01-${10 + random.nextInt(10)}" }),
    )

    private fun periods(m: Int) = columnStoreOf(
        "start" to DoubleColumn(DoubleArray(m) { random.nextInt(30).toDouble() / 2 }),
        "end" to DoubleColumn(DoubleArray(m) { random.nextInt(30).toDouble() / 2 + 3 }, NullMask.of(m) { it == 2 }),
        "kind" to dataColumnOf(String::class, List(m) { if (it == 4) null else "k${random.nextInt(3)}" }),
        "from" to dataColumnOf(String::class, List(m) { "2026-01-${10 + random.nextInt(10)}" }),
    )

    private fun assertSameJoin(expected: DataFrame<Int, String, Any?>, actual: DataFrame<Int, String, Any?>) {
        assertEquals(expected.columns().toList(), actual.columns().toList())
        assertEquals(expected.rowCount, actual.rowCount)
        for (column in expected.columns()) assertEquals(expected.readValues(column).toList(), actual.readValues(column).toList(), column)
    }

    private fun DataRow<*, String>.d(column: String): Double = double(column)

    @Test
    fun joinWhereAsJoinWith() {
        for ((n, m) in listOf(0 to 5, 5 to 0, 1 to 1, 60 to 9, 300 to 40)) {
            val left = events(n)
            val right = periods(m)
            for (l in listOf<DataFrame<*, String, *>>(left, left.sortBy("time"))) {
                for (type in JoinType.entries) {
                    val rename = { c: String -> "$c.right" }
                    // two inequalities
                    assertSameJoin(
                        l.joinWith(right, type, rename) { a, b -> a.d("time") >= b.d("start") && a.d("time") < b.d("end") },
                        l.joinWhere(right, type, rename) { "time" ge "start"; "time" lt "end" },
                    )
                    // one, each operator
                    assertSameJoin(l.joinWith(right, type, rename) { a, b -> a.d("time") > b.d("start") }, l.joinWhere(right, type, rename) { "time" gt "start" })
                    assertSameJoin(l.joinWith(right, type, rename) { a, b -> a.d("time") <= b.d("end") }, l.joinWhere(right, type, rename) { "time" le "end" })
                    // with an equality, hashed first
                    assertSameJoin(
                        l.joinWith(right, type, rename) { a, b -> a["kind"] != null && a["kind"] == b["kind"] && a.d("time") < b.d("end") },
                        l.joinWhere(right, type, rename) { "kind" eq "kind"; "time" lt "end" },
                    )
                    assertSameJoin(
                        l.joinWith(right, type, rename) { a, b -> a["kind"] != null && a["kind"] == b["kind"] },
                        l.joinWhere(right, type, rename) { "kind" eq "kind" },
                    )
                    // strings compared as sortBy orders them
                    assertSameJoin(
                        l.joinWith(right, type, rename) { a, b -> (a["day"] as String) >= (b["from"] as String) && a.d("time") > b.d("start") },
                        l.joinWhere(right, type, rename) { "day" ge "from"; "time" gt "start" },
                    )
                }
            }
        }
        assertFailsWith<IllegalArgumentException> { events(3).joinWhere(periods(3)) { } }
        assertFailsWith<IllegalArgumentException> { events(3).joinWhere(periods(3)) { "time" ge "nothing" } }
    }

    @Test
    fun crossJoin() {
        val left = events(7)
        val right = periods(3)
        val cross = left.crossJoin(right) { "$it.right" }
        val expected = left.joinWith(right, onCollision = { "$it.right" }) { _, _ -> true }
        assertSameJoin(expected, cross)
        for (r in 0 until cross.rowCount) for (c in cross.columns()) assertEquals(expected.getValueAt(r, c), cross.getValueAt(r, c))
        assertEquals(0, left.crossJoin(periods(0)) { "$it.right" }.rowCount)
        // a view: follows its sources
        val mutable = MutableColumnStoreDataFrame(columnStoreOf("a" to IntColumn(intArrayOf(1, 2))))
        val view = mutable.crossJoin(columnStoreOf("b" to IntColumn(intArrayOf(10, 20, 30))))
        assertEquals(6, view.rowCount)
        mutable.setValueAt(1, "a", 5)
        assertEquals(listOf<Any?>(1, 1, 1, 5, 5, 5), view.readValues("a").toList())
        assertEquals(listOf<Any?>(10, 20, 30, 10, 20, 30), view.readValues("b").toList())
    }

    @Test
    fun radixSortOfHalvesAsOfLongs() {
        for (d in tricky(200) + doubleArrayOf(Double.MIN_VALUE, -Double.MAX_VALUE, 1e300)) {
            val bits = d.toRawBits()
            assertEquals((bits ushr 32).toInt(), highBits(d), "$d")
            assertEquals(bits.toInt(), lowBits(d), "$d")
        }
        for (n in listOf(0, 1, 2, 100, 5000)) {
            val keys = LongArray(n) { if (random.nextBoolean()) random.nextLong() else random.nextInt(10).toLong() shl (32 * random.nextInt(2)) }
            val expected = IntArray(n) { it }.also { radixSort(it, keys.copyOf()) }
            val actual = IntArray(n) { it }.also { radixSort(it, IntArray(n) { (keys[it] ushr 32).toInt() }, IntArray(n) { keys[it].toInt() }) }
            assertEquals(expected.toList(), actual.toList(), "n = $n")
        }
        // the sort of a frame by numbers (on Kotlin/JS by halves), against a stable sort by comparator
        val df = frame(3000)
        val dense = df.readValues("dense").toList()
        for (column in listOf("d", "i", "l")) for (down in listOf(false, true)) {
            val values = df.readValues(column).toList()
            val order = values.indices.sortedWith { a, b ->
                val x = values[a] as Comparable<Any>?
                val y = values[b]
                when {
                    x == null && y == null -> 0
                    x == null -> 1
                    y == null -> -1
                    down -> (y as Comparable<Any>).compareTo(x)
                    else -> x.compareTo(y)
                }
            }
            val sorted = if (down) df.sortByDescending(column) else df.sortBy(column)
            assertEquals(order.map { values[it] }.map { (it as? Double)?.toBits() ?: it }, sorted.readValues(column).toList().map { (it as? Double)?.toBits() ?: it }, "$column, down $down")
            assertEquals(order.map { dense[it] }, sorted.readValues("dense").toList(), "$column, down $down: stable")
        }
    }

    @Test
    fun sortKeysAsASort() {
        for (n in listOf(0, 1, 2, 100, 5000)) {
            val keys = LongArray(n) { if (random.nextBoolean()) random.nextLong() else random.nextInt(10).toLong() }
            val copy = keys.copyOf()
            val sorted = sortKeys(keys)
            assertTrue(copy.contentEquals(keys), "keys left as they were")
            assertEquals(keys.map { it xor Long.MIN_VALUE }.sorted().map { it xor Long.MIN_VALUE }, sorted.toList())
        }
    }

    @Test
    fun emptyAndAllNull() {
        val empty = columnStoreOf("d" to DoubleColumn(DoubleArray(0)), "i" to IntColumn(IntArray(0)))
        assertNull(empty.median("d"))
        assertNull(empty.percentile("i", 50.0))
        assertEquals(2, empty.describe().rowCount)
        val nulls = columnStoreOf("d" to DoubleColumn(DoubleArray(4), NullMask.of(4) { true }))
        assertNull(nulls.median("d"))
        assertNull(nulls.describe().getValueAt(0, "top"))
        assertEquals(4, nulls.describe().getValueAt(0, "nulls"))
        assertEquals(0, nulls.describe().getValueAt(0, "unique"))
        assertEquals(listOf<Any?>(0.0, 0.0, 0.0, 0.0), nulls.rowSum("s", "d").readValues("s").toList())
        assertEquals(listOf<Any?>(null, null, null, null), nulls.rowMin("s", "d").readValues("s").toList())
        assertEquals(0, empty.gather("d", "i", key = "k", value = "v").rowCount)
    }
}
