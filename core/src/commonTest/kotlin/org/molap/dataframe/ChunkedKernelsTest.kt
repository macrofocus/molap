/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The kernels made in chunks for speed against the sequential ones they replace: the same results. */
class ChunkedKernelsTest {
    private fun <T> forced(block: () -> T): T {
        ParallelGroups.forced = true
        try { return block() } finally { ParallelGroups.forced = false }
    }

    @Test
    fun radixSortInChunksIsTheStableSort() {
        val random = Random(3)
        val n = 3000
        // few distinct keys (stability seen), keys sharing digits (passes skipped), keys of all 64 bits
        for (keyOf in listOf<(Int) -> Long>({ random.nextLong(5) }, { random.nextLong(1L shl 40) shl 20 }, { random.nextLong() })) {
            val keys = LongArray(n) { keyOf(it) }
            val sorted = forced { IntArray(n) { it }.also { radixSort(it, keys.copyOf()) } }
            val expected = (0 until n).sortedWith(compareBy<Int> { keys[it] xor Long.MIN_VALUE }).toIntArray()
            assertContentEquals(expected, sorted)
        }
    }

    @Test
    fun radixSortOfManyRowsIsTheStableSort() {
        val random = Random(37)
        // more rows than a part sorted on one thread, spread evenly or not among the parts
        val keysOf = listOf<Pair<String, (Int) -> Long>>(
            "all 64 bits" to { random.nextLong() },
            "one key" to { 42L },
            "few keys" to { random.nextLong(3) },
            "two far apart" to { if (random.nextBoolean()) Long.MIN_VALUE else 0L },
            "from 0 to 1" to { sortableBits(random.nextDouble()) },
            "from -1 to 1" to { sortableBits(random.nextDouble(-1.0, 1.0)) },
            "small, and a few large" to { if (it % 1000 == 0) random.nextLong() else random.nextLong(1L shl 20) },
            "in order" to { it.toLong() },
            "in the reverse order" to { -it.toLong() },
        )
        for (n in listOf((1 shl 15) + 1, 150_000)) for ((name, keyOf) in keysOf) {
            val keys = LongArray(n) { keyOf(it) }
            val sorted = forced { IntArray(n) { it }.also { radixSort(it, keys.copyOf()) } }
            // each row once, the keys in order, the rows of the same key in theirs
            val seen = BooleanArray(n)
            for (i in 0 until n) {
                assertTrue(!seen[sorted[i]], "$name: row ${sorted[i]} once")
                seen[sorted[i]] = true
                if (i == 0) continue
                val before = keys[sorted[i - 1]] xor Long.MIN_VALUE
                val key = keys[sorted[i]] xor Long.MIN_VALUE
                assertTrue(before < key || (before == key && sorted[i - 1] < sorted[i]), "$name, $n rows: in order at $i")
            }
        }
    }

    @Test
    fun keysOfManyRowsSorted() {
        val random = Random(41)
        val keysOf = listOf<Pair<String, (Int) -> Long>>(
            "all 64 bits" to { random.nextLong() },
            "one key" to { 42L },
            "few keys far apart" to { random.nextLong(3) shl 61 },
            "from 0 to 1" to { sortableBits(random.nextDouble()) },
            "from -1 to 1" to { sortableBits(random.nextDouble(-1.0, 1.0)) },
            "small, and a few large" to { if (it % 1000 == 0) random.nextLong() else random.nextLong(1L shl 20) },
            "a narrow range" to { random.nextLong(1000) },
            "in the reverse order" to { -it.toLong() },
        )
        for (n in listOf(1, 100, (1 shl 15) + 1, 150_000)) for ((name, keyOf) in keysOf) {
            val keys = LongArray(n) { keyOf(it) }
            val given = keys.copyOf()
            val expected = LongArray(n) { keys[it] xor Long.MIN_VALUE }.also { it.sort() }
            for (sorted in listOf(forced { sortKeysInChunks(keys) }, forced { sortKeys(keys) }))
                assertTrue(expected.indices.all { (sorted[it] xor Long.MIN_VALUE) == expected[it] }, "$name, $n keys")
            assertContentEquals(given, keys, "$name: left as they are")
        }
    }

    @Test
    fun columnsOfStringsFromCollectionsAsAddedOneByOne() {
        for (distinct in listOf(5, 3000)) {
            val values = List(3000) { if (it % 13 == 0) null else "s${(it * 7) % distinct}" }
            val added = DataColumnBuilder(String::class).addAll(values).build()
            for (given in listOf(values, ArrayDeque(values), values.asIterable())) {
                val column = forced { dataColumnOf(String::class, given) }
                assertEquals(added::class, column::class)
                assertEquals(values, List(column.size) { column[it] })
                if (column is DictionaryColumn<*>) assertEquals((added as DictionaryColumn<*>).dictionary, column.dictionary)
            }
        }
        assertEquals(0, forced { dataColumnOf(String::class, emptyList()) }.size)
        // a value that is not a string: refused as before
        assertFailsWith<IllegalArgumentException> { forced { dataColumnOf(String::class, listOf("a", 1, "b")) } }
        // the column does not change with the list it was made of
        val list = MutableList<Any?>(100) { "v$it" }
        val column = forced { dataColumnOf(String::class, list) }
        list[0] = "other"
        assertEquals("v0", column[0])
    }

    @Test
    fun manyStringsSortedAsTheyCompare() {
        val random = Random(47)
        val alphabet = listOf("a", "b", "\u0000", "z", "\u00fe", "\u00ff", "\u0100", "\u4e2d", "\uffff", "\ud83d\ude00")
        val stringsOf = listOf<Pair<String, (Int) -> String>>(
            "a shared start" to { "user-${random.nextInt(1_000_000)}" },
            "one string" to { "the same" },
            "many times each" to { "a long name shared by all of them, ${random.nextInt(7)}" },
            "long starts of few kinds" to { "${"x".repeat(random.nextInt(4) * 9)}${random.nextInt(5000)}" },
            "ends of each other" to { "ab".repeat(random.nextInt(40)) },
            "empty, zeros" to { "\u0000".repeat(random.nextInt(12)) },
            "of all characters" to { List(random.nextInt(14)) { alphabet[random.nextInt(alphabet.size)] }.joinToString("") },
            "of the first 256" to { List(random.nextInt(14)) { alphabet[random.nextInt(6)] }.joinToString("") },
        )
        for (n in listOf(3, 1023, 1024, 20_000)) for ((name, stringOf) in stringsOf) {
            val strings = List(n) { stringOf(it) }
            val expected = strings.indices.sortedWith { a, b -> strings[a].compareTo(strings[b]) }
            assertEquals(expected, sortedStrings(strings).toList(), "$name, $n strings")
            if (n > 1023) assertEquals(expected, forced { sortedStrings(strings) }.toList(), "$name, $n strings in chunks")
        }
    }

    @Test
    fun framesConcatenatedInChunksAsAtOnce() {
        val random = Random(43)
        fun frame(n: Int, seed: String, nulls: Boolean, more: Boolean) = columnStoreOf(*listOfNotNull(
            "text" to dataColumnOf(String::class, List(n) { if (nulls && it % 7 == 0) null else "$seed${random.nextInt(20)}" }),
            "x" to dataColumnOf(Double::class, List(n) { if (nulls && it % 5 == 0) null else random.nextDouble() }),
            "i" to dataColumnOf(Int::class, List(n) { if (nulls && it % 11 == 0) null else random.nextInt() }),
            "l" to dataColumnOf(Long::class, List(n) { random.nextLong() }),
            "b" to dataColumnOf(Boolean::class, List(n) { random.nextBoolean() }),
            if (more) "only" to dataColumnOf(String::class, List(n) { "o${it % 4}" }) else null,
        ).toTypedArray())
        val a = frame(3000, "a", nulls = false, more = true)
        val b = frame(2000, "b", nulls = false, more = false)
        val c = frame(1000, "a", nulls = true, more = false)
        for (parts in listOf(listOf(a, a), listOf(a, b), listOf(b, a), listOf(a, c, b), listOf(c, a), listOf(a.sortBy("x"), b))) {
            val all = forced { parts.drop(1).fold(parts[0] as DataFrame<*, String, *>) { x, y -> x.concat(y) }.toColumnStore() }
            for (column in listOf("text", "x", "i", "l", "b", "only")) {
                val expected = parts.flatMap { part -> if (part.columnIndex.contains(column)) part.readValues(column).toList() else List(part.rowCount) { null } }
                assertEquals(expected, all.readValues(column).toList(), column)
            }
        }
    }

    @Test
    fun dictionariesInChunksAreThoseOfOneAfterTheOther() {
        val random = Random(5)
        for (distinct in listOf(3, 100, 2000)) {
            val values = List(3000) { if (it % 17 == 0) null else "v${random.nextInt(distinct)}" }
            val chunked = forced { dataColumnOf(String::class, values) }
            val sequential = dataColumnOf(String::class, values)
            assertEquals(sequential::class, chunked::class)
            if (chunked is DictionaryColumn<*>) {
                sequential as DictionaryColumn<*>
                assertEquals(sequential.dictionary, chunked.dictionary)
                assertContentEquals(sequential.codes, chunked.codes)
            }
            assertEquals(values, List(values.size) { chunked[it] })
        }
    }

    /** The columns of a frame, their classes and their values, to compare two (NaN equal to itself, boxed). */
    private fun contents(df: DataFrame<Int, String, Any?>): List<Triple<String, Any, List<Any?>>> =
        df.columns().map { c -> Triple(c, df.getColumnClass(c), df.readValues(c).toList()) }

    @Test
    fun pivotsAndGathersInChunksAsAtOnce() {
        val random = Random(13)
        val n = 3000
        val df = columnStoreOf(
            "key" to dataColumnOf(String::class, List(n) { if (it % 31 == 0) null else "k${random.nextInt(40)}" }),
            "across" to dataColumnOf(Int::class, List(n) { if (it % 23 == 0) null else random.nextInt(9) }),
            "x" to dataColumnOf(Double::class, List(n) { when (it % 19) { 0 -> null; 1 -> Double.NaN; else -> random.nextDouble() } }),
            "y" to DoubleColumn(DoubleArray(n) { random.nextDouble() }),
            "q" to IntColumn(IntArray(n) { random.nextInt(50) }),
        )
        val shapes = listOf<Pair<String, () -> DataFrame<Int, String, Any?>>>(
            "counts" to { df.groupBy("key").pivotCounts("across") },
            "matches" to { df.groupBy("key").pivotMatches("across") },
            "sum" to { df.groupBy("key").pivot("across").sum("x") },
            "mean" to { df.groupBy("key").pivot("across").mean("x") },
            "min" to { df.groupBy("key").pivot("across").min("y") },
            "first" to { df.groupBy("key").pivot("across").first("q") },
            "of a view" to { df.filterDouble("y") { it > 0.3 }.groupBy("key").pivotCounts("across") },
            "gather" to { df.gather("y", "q", key = "name", value = "v") },
            "gather nulls" to { df.gather("x", "q", "y", key = "name", value = "v") },
            "gather without nulls" to { df.gather("x", "q", key = "name", value = "v", dropNulls = true) },
            "gather texts and numbers" to { df.gather("key", "q", key = "name", value = "v") },
        )
        for ((name, shape) in shapes) assertEquals(contents(shape()), forced { contents(shape()) }, name)

        // against the rows, one by one
        val keys = df.readValues("key")
        val across = df.readValues("across")
        val counts = forced { df.groupBy("key").pivotCounts("across").toColumnStore() }
        assertEquals(listOf("key") + across.distinct().map { it?.toString() ?: "null" }, counts.columns())
        for (r in 0 until counts.rowCount) for (a in across.distinct()) {
            assertEquals((0 until n).count { keys[it] == counts.getValueAt(r, "key") && across[it] == a }, counts.getValueAt(r, a?.toString() ?: "null"))
        }
        val x = df.readValues("x")
        val q = df.readValues("q")
        val gathered = forced { df.gather("x", "q", key = "name", value = "v").toColumnStore() }
        assertEquals((0 until n).flatMap { listOf(x[it], (q[it] as Int).toDouble()) }, gathered.readValues("v").toList())
        assertEquals((0 until n).flatMap { listOf("x", "q") }, gathered.readValues("name").toList())
        assertEquals((0 until n).flatMap { listOf(keys[it], keys[it]) }, gathered.readValues("key").toList())
    }

    @Test
    fun statisticsOfDoublesInChunks() {
        val random = Random(7)
        val values = DoubleArray(2999) { random.nextDouble(-1.0, 1.0) }
        val exact = values.sum()
        for (force in listOf(false, true)) {
            val df = columnStoreOf("x" to DoubleColumn(values.copyOf()))
            val (sum, std, median) = if (force) forced { Triple(df.sum("x"), df.std("x"), df.median("x")) } else Triple(df.sum("x"), df.std("x"), df.median("x"))
            assertEquals(exact, sum, 1e-12)
            val mean = exact / values.size
            assertEquals(kotlin.math.sqrt(values.sumOf { (it - mean) * (it - mean) } / (values.size - 1)), std, 1e-12)
            assertEquals(values.sorted()[values.size / 2], median)
            assertEquals(values.min(), df.min("x"))
            assertEquals(values.max(), df.max("x"))
        }
        // a NaN makes min and max NaN; the median of numbers with a NaN as sorted (NaN last)
        val withNaN = values.copyOf().also { it[10] = Double.NaN }
        val df = columnStoreOf("x" to DoubleColumn(withNaN))
        assertTrue(df.min("x")!!.isNaN())
        assertEquals(withNaN.sorted()[withNaN.size / 2], df.median("x"))
    }

    @Test
    fun statisticsOfLanesAcrossBlocksToTheBit() {
        val random = Random(17)
        // around the blocks of 1,024 numbers and the eight lanes, from the start and from within
        for (n in listOf(0, 1, 7, 8, 9, 1023, 1024, 1025, 1031, 1032, 2048, 5003)) for (from in listOf(0, 3)) {
            val values = DoubleArray(from + n) { random.nextDouble(-1e6, 1e6) }
            val (sum, min, max, nan) = statisticsOfLanes(values, from, values.size)
            val numbers = values.drop(from)
            assertEquals(sumOfLanes(values, from, values.size).toRawBits(), sum.toRawBits(), "sum of $n from $from")
            assertEquals(numbers.minOrNull() ?: Double.POSITIVE_INFINITY, min, "min of $n from $from")
            assertEquals(numbers.maxOrNull() ?: Double.NEGATIVE_INFINITY, max, "max of $n from $from")
            assertEquals(0.0, nan)
            if (n > 0) for (k in listOf(from, from + n / 2, from + n - 1)) {
                assertEquals(1.0, statisticsOfLanes(values.copyOf().also { it[k] = Double.NaN }, from, values.size)[3], "NaN at $k of $n")
            }
        }
    }

    @Test
    fun sumsOfLanesAcrossBlocksToTheBit() {
        val random = Random(23)
        // as the lanes added in one loop, whatever the blocks of 1,024 numbers
        for (n in listOf(0, 1, 3, 4, 7, 8, 9, 1023, 1024, 1025, 1031, 1032, 2048, 5003)) for (from in listOf(0, 3)) {
            val values = DoubleArray(from + n) { random.nextDouble(-1e6, 1e6) }
            val sums = DoubleArray(8)
            for (k in 0 until n) sums[if (k < n - n % 8) k % 8 else 0] += values[from + k]
            val sum = ((sums[0] + sums[1]) + (sums[2] + sums[3])) + ((sums[4] + sums[5]) + (sums[6] + sums[7]))
            assertEquals(sum.toRawBits(), sumOfLanes(values, from, values.size).toRawBits(), "sum of $n from $from")
            val mean = 12.5
            val squares = DoubleArray(4)
            for (k in 0 until n) { val d = values[from + k] - mean; squares[if (k < n - n % 4) k % 4 else 0] += d * d }
            val expected = (squares[0] + squares[1]) + (squares[2] + squares[3])
            assertEquals(expected.toRawBits(), squaresOfLanes(values, from, values.size, mean).toRawBits(), "squares of $n from $from")
        }
    }

    @Test
    fun rowCountsInChunks() {
        val random = Random(29)
        // few groups (counted in chunks), and as many as rows (counted in one pass)
        for (n in listOf(0, 1, 1023, 1025, 5003)) for (count in listOf(1, 3, 5003)) {
            val codes = IntArray(n) { random.nextInt(count) }
            val expected = IntArray(count).also { for (g in codes) it[g]++ }
            val groups = Groups(count, codes, IntArray(count))
            assertContentEquals(expected, rowCounts(groups), "$n rows, $count groups")
            assertContentEquals(expected, forced { rowCounts(groups) }, "$n rows, $count groups, in chunks")
        }
    }

    @Test
    fun statisticsInBlocksAsOneAfterTheOther() {
        val random = Random(11)
        fun double() = when (random.nextInt(20)) {
            0 -> Double.NaN
            1 -> Double.POSITIVE_INFINITY
            2 -> Double.NEGATIVE_INFINITY
            3 -> -0.0
            else -> random.nextDouble(-100.0, 100.0)
        }
        // around the blocks of NUMBER_BLOCK rows
        for (n in listOf(0, 1, 7, NUMBER_BLOCK - 1, NUMBER_BLOCK, NUMBER_BLOCK + 1, 5000)) {
            val nulls = NullMask.of(n) { random.nextInt(7) == 0 }
            val columns = listOf<DataColumn<*>>(
                DoubleColumn(DoubleArray(n) { random.nextDouble(-1.0, 1.0) }, nulls),
                DoubleColumn(DoubleArray(n) { double() }),
                DoubleColumn(DoubleArray(n) { double() }, nulls),
                IntColumn(IntArray(n) { random.nextInt(-1000, 1000) }, nulls),
                IntColumn(IntArray(n) { random.nextInt() }),
                LongColumn(LongArray(n) { random.nextLong(-1_000_000, 1_000_000) }, nulls),
            )
            for (column in columns) {
                // all rows, then rows of a view: some missing (-1), some repeated, in another order
                for (addresses in listOf(null, IntArray(n + 3) { if (it % 11 == 0) -1 else random.nextInt(maxOf(n, 1)) }.takeIf { n > 0 })) {
                    val slice = ColumnSlice(column, addresses)
                    for (finiteOnly in listOf(false, true)) {
                        val numbers = ArrayList<Double>()
                        slice.forEachDouble { _, v -> if (!finiteOnly || v.isFinite()) numbers.add(v) }
                        for (force in listOf(false, true)) {
                            val actual = if (force) forced { NumberStatistics.inBlocks(slice, finiteOnly) } else NumberStatistics.inBlocks(slice, finiteOnly)
                            val what = "$n rows of ${column::class.simpleName}${if (column.hasNulls) " with nulls" else ""}${if (addresses != null) ", a view" else ""}${if (finiteOnly) ", finite" else ""}${if (force) ", in chunks" else ""}"
                            assertEquals(numbers.size, actual.count, what)
                            val sum = numbers.sum()
                            if (sum.isFinite()) assertEquals(sum, actual.sum, 1e-9 * maxOf(1.0, numbers.sumOf { kotlin.math.abs(it) }), what) else assertEquals(sum.isNaN(), actual.sum.isNaN(), what)
                            when {
                                numbers.isEmpty() -> { assertEquals(null, actual.min, what); assertEquals(null, actual.max, what) }
                                numbers.any { it.isNaN() } -> { assertTrue(actual.min!!.isNaN(), what); assertTrue(actual.max!!.isNaN(), what) }
                                else -> { assertEquals(numbers.min(), actual.min, what); assertEquals(numbers.max(), actual.max, what) }
                            }
                        }
                    }
                }
                // the standard deviation of the frame's view of them, against its definition
                if (n > 1) {
                    val df = columnStoreOf("x" to column)
                    val numbers = ArrayList<Double>()
                    ColumnSlice(column, null).forEachDouble { _, v -> numbers.add(v) }
                    val mean = numbers.average()
                    val expected = kotlin.math.sqrt(numbers.sumOf { (it - mean) * (it - mean) } / (numbers.size - 1))
                    val std = forced { df.std("x") }
                    if (expected.isFinite()) assertEquals(expected, std, 1e-9 * maxOf(1.0, expected)) else assertTrue(std.isNaN() || std.isInfinite())
                }
            }
        }
        // a column without values, read through a view of rows that have none (an unmatched join)
        val none = NumberStatistics.inBlocks(ColumnSlice(DoubleColumn(DoubleArray(0)), IntArray(5) { -1 }), finiteOnly = false)
        assertEquals(0, none.count)
        assertEquals(null, none.min)
    }

    @Test
    fun medianOfManyValuesReadInPlace() {
        // past the size from which the median is selected from a sample, values in place, zeros of both signs
        val random = Random(11)
        for (n in listOf(40_000, 40_001)) {
            val values = DoubleArray(n) { if (it % 10 == 0) (if (it % 20 == 0) -0.0 else 0.0) else random.nextDouble(-1.0, 1.0) }
            val copy = values.copyOf()
            val expected = values.sorted().let { if (n % 2 == 1) it[n / 2] else (it[n / 2 - 1] + it[n / 2]) / 2 }
            assertEquals(expected, columnStoreOf("x" to DoubleColumn(values)).median("x"))
            assertEquals(expected, forced { columnStoreOf("x" to DoubleColumn(values)).median("x") })
            assertContentEquals(copy, values)
        }
    }

    @Test
    fun concatenatedWholeColumnsAreCopied() {
        val a = columnStoreOf("d" to DoubleColumn(doubleArrayOf(1.0, 2.0)), "i" to IntColumn(intArrayOf(1, 2)), "s" to dataColumnOf(String::class, listOf("x", "y")))
        val b = columnStoreOf("d" to DoubleColumn(doubleArrayOf(3.0)), "i" to IntColumn(intArrayOf(3), NullMask.of(1) { true }), "s" to dataColumnOf(String::class, listOf("y")))
        val c = a.concat(b, a).toColumnStore()
        assertEquals(listOf(1.0, 2.0, 3.0, 1.0, 2.0), c.readValues("d").toList())
        assertEquals(listOf(1, 2, null, 1, 2), c.readValues("i").toList())
        assertEquals(listOf("x", "y", "y", "x", "y"), c.readValues("s").toList())
    }

    @Test
    fun semiAndAntiJoinsKeepTheirRows() {
        val left = columnStoreOf("k" to dataColumnOf(String::class, List(50) { "k${it % 7}" }), "i" to IntColumn(IntArray(50) { it }))
        val right = columnStoreOf("k" to dataColumnOf(String::class, listOf("k1", "k4", "k6")))
        val keys = setOf("k1", "k4", "k6")
        assertEquals((0 until 50).filter { "k${it % 7}" in keys }, left.filterJoin(right, "k").readValues("i").toList())
        assertEquals((0 until 50).filter { "k${it % 7}" !in keys }, left.excludeJoin(right, "k").readValues("i").toList())
    }

    @Test
    fun sortKeysInChunksIsTheSort() {
        val random = Random(17)
        for (keyOf in listOf<(Int) -> Long>({ random.nextLong(5) }, { random.nextLong(1L shl 40) shl 20 }, { random.nextLong() })) {
            val keys = LongArray(3001) { keyOf(it) }
            val copy = keys.copyOf()
            val expected = keys.sortedWith(compareBy { it xor Long.MIN_VALUE }).toLongArray()
            assertContentEquals(expected, sortKeysInChunks(keys))
            assertContentEquals(expected, forced { sortKeys(keys) })
            assertContentEquals(copy, keys)
        }
    }

    /**
     * joinWhere on ranges in chunks of the left rows, as joinWith: ranges that do not overlap (the rows in the same order
     * by both bounds, matched by the intersection of the two ranges), shuffled, and ranges that overlap.
     */
    @Test
    fun joinWhereOfRangesInChunks() {
        val random = Random(13)
        val n = 500
        val left = columnStoreOf(
            "v" to DoubleColumn(DoubleArray(n) { if (it % 50 == 0) Double.NaN else random.nextInt(-5, 125) / 10.0 }),
            "i" to IntColumn(IntArray(n) { it }),
        )
        val bands = columnStoreOf("lo" to DoubleColumn(DoubleArray(10) { it.toDouble() }), "hi" to DoubleColumn(DoubleArray(10) { it + 1.0 }), "b" to IntColumn(IntArray(10) { it }))
        val starts = DoubleArray(10) { random.nextInt(0, 100) / 10.0 }
        val overlapping = columnStoreOf("lo" to DoubleColumn(starts), "hi" to DoubleColumn(DoubleArray(10) { starts[it] + random.nextInt(1, 40) / 10.0 }), "b" to IntColumn(IntArray(10) { it }))
        for (right in listOf(bands, bands.shuffle(3).toColumnStore(), overlapping)) {
            val expected = left.joinWith(right) { a, b -> a.double("v") >= b.double("lo") && a.double("v") < b.double("hi") }.toColumnStore()
            for (chunked in listOf(false, true)) {
                val join = { left.joinWhere(right) { "v" ge "lo"; "v" lt "hi" }.toColumnStore() }
                val actual = if (chunked) forced(join) else join()
                assertEquals(expected.readValues("i").toList(), actual.readValues("i").toList())
                assertEquals(expected.readValues("b").toList(), actual.readValues("b").toList())
            }
        }
    }

    /** describe of the columns in parallel, their numbers sorted and their runs counted in chunks: as one after the other. */
    @Test
    fun describeInChunks() {
        val random = Random(19)
        val n = 2000
        val df = columnStoreOf(
            "id" to IntColumn(IntArray(n) { it }),
            "few" to IntColumn(IntArray(n) { random.nextInt(4) }),
            "wide" to IntColumn(IntArray(n) { random.nextInt() }),
            // runs of ties across the chunks, the most frequent tied
            "ties" to DoubleColumn(DoubleArray(n) { (random.nextInt(6) - 3) / 2.0 }),
            "zeros" to DoubleColumn(DoubleArray(n) { when (it % 4) { 0 -> -0.0; 1 -> 0.0; else -> random.nextDouble() } }),
            "nan" to DoubleColumn(DoubleArray(n) { if (it == 7) Double.NaN else random.nextDouble() }),
            "nulls" to DoubleColumn(DoubleArray(n) { random.nextDouble() }, NullMask.of(n) { it % 9 == 0 }),
            "s" to dataColumnOf(String::class, List(n) { if (it % 11 == 0) null else "s${random.nextInt(30)}" }),
        )
        val expected = df.describe()
        val actual = forced { df.describe() }
        assertEquals(expected.rowCount, actual.rowCount)
        for (r in 0 until expected.rowCount) for (c in expected.columns()) {
            val e = expected.getValueAt(r, c)
            val a = actual.getValueAt(r, c)
            // the means and deviations summed in lanes: their last bits may differ
            if (e is Double && a is Double && !e.isNaN() && (c == "mean" || c == "std")) assertEquals(e, a, 1e-12 * maxOf(1.0, kotlin.math.abs(e)), "$c of ${expected.getValueAt(r, "name")}")
            else assertEquals(e, a, "$c of ${expected.getValueAt(r, "name")}")
        }
    }

    /** Texts parsed in chunks of rows, then put end to end: as in one piece. */
    @Test
    fun textsParsedInChunks() {
        val n = 300
        val cases = listOf(
            List(n) { it.toString() },
            // integers, a decimal in a later chunk
            List(n) { if (it == 250) "0.5" else (it - 100).toString() },
            // integers, one of a Long in a later chunk, then a decimal or one beyond a Long in another
            List(n) { if (it == 150) "1234567890123456781" else it.toString() },
            List(n) { if (it == 150) "1234567890123456781" else if (it == 250) "0.5" else it.toString() },
            List(n) { if (it == 150) "1234567890123456781" else if (it == 250) "9223372036854775808" else if (it < 50) null else it.toString() },
            // blanks and nulls in some chunks only
            List(n) { if (it in 40 until 60) " " else if (it == 299) null else "${it}e-1" },
            // a word in the last chunk: not numbers
            List(n) { if (it == 299) "x" else it.toString() },
            List(n) { if (it < 100) null else "NaN" },
        )
        for (texts in cases) {
            val df = columnStoreOf("t" to dataColumnOf(String::class, texts))
            val expected = df.parse()
            val actual = forced { df.parse() }
            assertEquals(expected.getColumnClass("t"), actual.getColumnClass("t"))
            assertEquals(expected.readValues("t").toList(), actual.readValues("t").toList())
        }
    }

    /** The sum alone (a column of doubles whose statistics are not computed yet) is the sum of the statistics, to the bit. */
    @Test
    fun sumAloneIsThatOfTheStatistics() {
        val random = Random(23)
        for (n in listOf(0, 1, 7, 9, 3001)) {
            val values = DoubleArray(n) { random.nextDouble(-1e6, 1e6) }
            for (force in listOf(false, true)) {
                val run = { columnStoreOf("x" to DoubleColumn(values)).sum("x") }
                val alone = if (force) forced(run) else run()
                val df = columnStoreOf("x" to DoubleColumn(values))
                val mean = if (force) forced { df.mean("x") } else df.mean("x")
                val sum = if (force) forced { df.sum("x") } else df.sum("x")
                assertEquals(sum.toRawBits(), alone.toRawBits(), "$n")
                if (n > 0) assertEquals(sum / n, mean)
            }
        }
        assertTrue(columnStoreOf("x" to DoubleColumn(doubleArrayOf(1.0, Double.NaN))).sum("x").isNaN())
    }

    /** A join on keys of strings not held in a dictionary on the right (an open-addressing table of its rows): as by hand. */
    @Test
    fun joinOnManyKeysAsByHand() {
        val random = Random(29)
        val n = 3000
        val leftKeys = List(n) { if (it % 97 == 0) null else "u${random.nextInt(1500)}" }
        // distinct, then repeated keys on the right, and a key of two columns
        for (rightKeys in listOf(List(800) { "u${it * 2}" }, List(800) { if (it % 50 == 0) null else "u${random.nextInt(400)}" })) {
            val left = columnStoreOf("k" to dataColumnOf(String::class, leftKeys), "i" to IntColumn(IntArray(n) { it }), "p" to IntColumn(IntArray(n) { it % 2 }))
            val right = columnStoreOf("k" to dataColumnOf(String::class, rightKeys), "j" to IntColumn(IntArray(rightKeys.size) { it }), "p" to IntColumn(IntArray(rightKeys.size) { it % 2 }))
            val expected = ArrayList<Pair<Int, Int>>()
            for (i in 0 until n) for (j in rightKeys.indices) if (leftKeys[i] != null && leftKeys[i] == rightKeys[j]) expected.add(i to j)
            val joined = left.innerJoin(right, "k") { "$it.right" }
            assertEquals(expected.map { it.first }, joined.readValues("i").toList())
            assertEquals(expected.map { it.second }, joined.readValues("j").toList())
            val two = left.innerJoin(right, "k", "p")
            val expectedTwo = expected.filter { (i, j) -> i % 2 == j % 2 }
            assertEquals(expectedTwo.map { it.first }, two.readValues("i").toList())
            assertEquals(expectedTwo.map { it.second }, two.readValues("j").toList())
        }
    }

    private fun frameToSort(n: Int): DataFrame<Int, String, *> {
        val random = Random(31)
        val special = listOf(Double.NaN, -0.0, 0.0, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)
        fun number() = if (random.nextInt(3) == 0) special[random.nextInt(special.size)] else random.nextInt(-20, 20) / 4.0
        return columnStoreOf(
            "id" to IntColumn(IntArray(n) { it }),
            "text" to dataColumnOf(String::class, List(n) { if (random.nextInt(9) == 0) null else listOf("b", "", "a", "\u00e9", "ab", "B")[random.nextInt(6)] }),
            "many" to dataColumnOf(String::class, List(n) { "u${random.nextInt(n / 3 + 1)}" }),
            "double" to DoubleColumn(DoubleArray(n) { number() }),
            "nullable" to dataColumnOf(Double::class, List(n) { if (random.nextInt(9) == 0) null else number() }),
            "int" to dataColumnOf(Int::class, List(n) { if (random.nextInt(9) == 0) null else random.nextInt(-9, 9) }),
            // too far apart for their offsets to be ints
            "far" to dataColumnOf(Int::class, List(n) { when (random.nextInt(9)) { 0 -> null; 1 -> Int.MIN_VALUE; 2 -> Int.MAX_VALUE; else -> random.nextInt() } }),
            "long" to dataColumnOf(Long::class, List(n) { when (random.nextInt(9)) { 0 -> null; 1 -> Long.MIN_VALUE; 2 -> Long.MAX_VALUE; else -> random.nextLong(-9, 9) } }),
            "boolean" to dataColumnOf(Boolean::class, List(n) { if (random.nextInt(9) == 0) null else random.nextBoolean() }),
        )
    }

    /** The rows of [rows] in the order of the columns, compared value by value: Kotlin's stable sort. */
    private fun sortedByHand(df: DataFrame<*, String, *>, rows: List<Int>, columns: List<String>, descending: List<Boolean>, nullsFirst: List<Boolean>): List<Int> {
        val values = columns.map { df.readValues(it) }
        return rows.sortedWith { a, b ->
            var c = 0
            for (k in columns.indices) {
                val x = values[k][a]
                val y = values[k][b]
                @Suppress("UNCHECKED_CAST")
                c = when {
                    x == null || y == null -> if (x == null && y == null) 0 else if ((x == null) == nullsFirst[k]) -1 else 1
                    descending[k] -> (y as Comparable<Any>).compareTo(x)
                    else -> (x as Comparable<Any>).compareTo(y)
                }
                if (c != 0) break
            }
            c
        }
    }

    private val sortings = listOf(
        listOf("text"), listOf("many"), listOf("double"), listOf("nullable"), listOf("int"), listOf("far"), listOf("long"), listOf("boolean"), listOf("id"),
        listOf("text", "double"), listOf("int", "text"), listOf("boolean", "many", "nullable"), listOf("text", "far"),
    )

    /** The frame, some of its rows, all of them in another order, and rows of a left join, some without a match. */
    private fun views(df: DataFrame<Int, String, *>): List<DataFrame<*, String, *>> = listOf(
        df,
        df.filterRows { d -> IntArray(d.rowCount / 2) { it * 2 } },
        df.sortBy("many"),
        columnStoreOf("id" to IntColumn(IntArray(df.rowCount) { it * 2 })).leftJoin(df, "id"),
    )

    @Test
    fun sortsAreThoseByHand() {
        for (n in listOf(0, 1, 2, 7, 700)) for (df in views(frameToSort(n))) for (columns in sortings) for (down in listOf(false, true)) for (first in listOf(false, true)) {
            val descending = columns.indices.map { (it % 2 == 0) == down }
            val nullsFirst = columns.map { first }
            val expected = sortedByHand(df, List(df.rowCount) { it }, columns, descending, nullsFirst)
            for (force in listOf(false, true)) {
                val sort = { df.sortedAddresses(columns, descending, nullsFirst).toList() }
                assertEquals(expected, if (force) forced(sort) else sort(), "$n rows by $columns, descending $descending, nulls first $first, in chunks $force")
            }
        }
    }

    /** The first row of each group sorted within, found without sorting: as by hand, the groups in each of their orders. */
    @Test
    fun firstRowsOfSortedGroupsAreThoseByHand() {
        for (n in listOf(0, 1, 7, 300)) for (df in views(frameToSort(n))) for (key in listOf("text", "many", "int")) for (columns in sortings) for (down in listOf(false, true)) {
            val descending = columns.map { down }
            val nullsFirst = columns.indices.map { it % 2 == 1 }
            val ids = df.readValues("id")
            val keys = df.readValues(key)
            val rows = List(df.rowCount) { it }.groupBy { keys[it] }.values.toList()
            val firsts = rows.map { ids[sortedByHand(df, it, columns, descending, nullsFirst).first()] }
            val byCount = rows.indices.sortedByDescending { rows[it].size }.map { firsts[it] }
            for (force in listOf(false, true)) {
                val check = {
                    val groups = df.groupBy(key).sortBy { RowOrder(columns, descending, nullsFirst) }
                    val what = "$n rows, groups of $key by $columns, descending $down, in chunks $force"
                    assertEquals(firsts, groups.first().readValues("id").toList(), what)
                    assertEquals(firsts, groups.head(1).readValues("id").toList(), what)
                    assertEquals(byCount, groups.sortByCount().first().readValues("id").toList(), what)
                    assertEquals(firsts, groups.sortByCount().head(1).readValues("id").toList(), what)
                }
                if (force) forced(check) else check()
            }
        }
    }

    /** The first rows of sorted groups by columns added with functions: each called once a row, on the thread that asks. */
    @Test
    fun firstRowsByColumnsComputedOnce() {
        val n = 40
        var calls = 0
        val df = columnStoreOf("g" to IntColumn(IntArray(n) { it % 4 }), "id" to IntColumn(IntArray(n) { it }))
            .add("a") { calls++; (it.int("id") * 7) % 11 }.add("b") { it.int("a") % 3 }
        for (force in listOf(false, true)) {
            val first = { df.groupBy("g").sortBy("b", "a").first().readValues("id").toList() }
            val firsts = if (force) forced(first) else first()
            val expected = (0 until 4).map { g -> (0 until n).filter { it % 4 == g }.minWith(compareBy({ (it * 7) % 11 % 3 }, { (it * 7) % 11 })) }
            assertEquals<List<Any?>>(expected, firsts)
        }
        assertEquals(n, calls)
    }

    /** Values of several classes, compared as texts or as numbers: the first row is that of the sorted group all the same. */
    @Test
    fun firstRowsOfMixedValuesAreThoseSorted() {
        for (values in listOf(listOf(10, "5", 9), listOf(5, Double.NaN, 1), listOf("b", 1.5, null, 2))) {
            val df = columnStoreOf("g" to IntColumn(IntArray(values.size)), "id" to IntColumn(IntArray(values.size) { it }), "v" to dataColumnOf(Any::class, values))
            val sorted = df.groupBy("g").sortBy("v").concat().readValues("id")
            assertEquals(listOf(sorted[0]), df.groupBy("g").sortBy("v").first().readValues("id").toList(), "$values")
            assertEquals(listOf(sorted[0]), df.groupBy("g").sortBy("v").head(1).readValues("id").toList(), "$values")
        }
    }

    /** The first rows asked for before and after the rows are sorted within the groups. */
    @Test
    fun firstRowsOfGroupsSortedAlready() {
        val df = frameToSort(200)
        for (columns in listOf(arrayOf("many"), arrayOf("double"), arrayOf("text", "int"))) {
            val groups = df.groupBy("text").sortBy(*columns)
            val before = listOf(groups.first(), groups.sortByCount().first(), groups.head(1)).map { it.readValues("id").toList() }
            groups.last().readValues("id")
            assertEquals(before, listOf(groups.first(), groups.sortByCount().first(), groups.head(1)).map { it.readValues("id").toList() })
        }
    }
}
