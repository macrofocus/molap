/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/** isDuplicated, isUnique, isFirstDistinct, distinct(keep), topK and bottomK, as Polars 2.2. */
class DuplicatesTest {
    private fun frame() = columnStoreOf(
        "g" to dataColumnOf("a", "b", "a", "c", "a", null, null),
        "v" to dataColumnOf(Double::class, listOf(1.0, 2.0, 3.0, 4.0, 1.0, 5.0, 6.0)),
    )

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    @Test
    fun duplicates() {
        val df = frame()
        assertEquals(listOf<Any?>(true, false, true, false, true, true, true), values(df.isDuplicated("g", into = "d"), "d"))
        assertEquals(listOf<Any?>(false, true, false, true, false, false, false), values(df.isUnique("g", into = "u"), "u"))
        assertEquals(listOf<Any?>(true, true, false, true, false, true, false), values(df.isFirstDistinct("g", into = "f"), "f"))
        // all the columns: rows 0 and 4 alike
        assertEquals(listOf<Any?>(true, false, false, false, true, false, false), values(df.isDuplicated(into = "d"), "d"))
        assertEquals(Boolean::class, df.isUnique("g", into = "u").getColumnClass("u"))
    }

    @Test
    fun distinctRows() {
        val df = frame()
        assertEquals(listOf<Any?>(1.0, 2.0, 4.0, 5.0), values(df.distinct("g", keep = Keep.FIRST), "v"))
        assertEquals(values(df.distinct("g"), "v"), values(df.distinct("g", keep = Keep.FIRST), "v"))
        assertEquals(listOf<Any?>(2.0, 4.0, 1.0, 6.0), values(df.distinct("g", keep = Keep.LAST), "v"))
        assertEquals(listOf<Any?>(2.0, 4.0), values(df.distinct("g", keep = Keep.NONE), "v"))
        assertEquals(listOf<Any?>(2.0, 3.0, 4.0, 5.0, 6.0), values(df.distinct(keep = Keep.NONE), "v"))
        assertEquals(4, df.nUnique("g"))
        // a change of the source followed
        val source = MutableColumnStoreDataFrame(frame())
        val unique = source.distinct("g", keep = Keep.NONE)
        source.setValueAt(5, "g", "d")
        assertEquals(listOf<Any?>(2.0, 4.0, 5.0, 6.0), values(unique, "v"))
    }

    @Test
    fun topAndBottom() {
        val df = columnStoreOf(
            "a" to dataColumnOf(Double::class, listOf(1.0, null, 3.0, 3.0, 2.0)),
            "i" to intColumnOf(0, 1, 2, 3, 4),
        )
        assertEquals(listOf<Any?>(2, 3, 4), values(df.topK(3, "a"), "i"))
        assertEquals(listOf<Any?>(0, 4, 2), values(df.bottomK(3, "a"), "i"))
        assertEquals(listOf<Any?>(0, 4, 2, 3, 1), values(df.bottomK(5, "a"), "i"))
        assertEquals(listOf<Any?>(2, 3, 4, 0, 1), values(df.topK(10, "a"), "i"))
        assertEquals(emptyList(), values(df.topK(0, "a"), "i"))
        // strings
        val names = columnStoreOf("s" to dataColumnOf("b", "a", "d", "c"))
        assertEquals(listOf<Any?>("d", "c"), values(names.topK(2, "s"), "s"))
        // against a sort, on random numbers with ties, NaN and nulls
        val random = Random(3)
        for (size in listOf(1, 5, 50, 500)) {
            val numbers = List(size) { if (random.nextInt(10) == 0) null else if (random.nextInt(20) == 0) Double.NaN else random.nextInt(30).toDouble() }
            val ints = List(size) { numbers[it]?.let { v -> if (v.isNaN()) 99 else v.toInt() } }
            val frame = columnStoreOf("v" to dataColumnOf(Double::class, numbers), "w" to dataColumnOf(Int::class, ints), "r" to IntColumn(IntArray(size) { it }))
            for (k in listOf(0, 1, 3, size / 2, size)) {
                for (column in listOf("v", "w")) {
                    assertEquals(values(frame.sortByDescending(column).take(k), "r"), values(frame.topK(k, column), "r"), "top $k of $size by $column")
                    assertEquals(values(frame.sortBy(column).take(k), "r"), values(frame.bottomK(k, column), "r"), "bottom $k of $size by $column")
                }
            }
        }
    }

    @Test
    fun topOfGroups() {
        val df = columnStoreOf(
            "g" to dataColumnOf("a", "b", "a", "b", "a", "a"),
            "v" to dataColumnOf(Double::class, listOf(1.0, 5.0, 3.0, null, 2.0, 3.0)),
            "i" to intColumnOf(0, 1, 2, 3, 4, 5),
        )
        assertEquals(listOf<Any?>(2, 5, 1, 3), values(df.groupBy("g").topK(2, "v"), "i"))
        assertEquals(listOf<Any?>(0, 4, 1, 3), values(df.groupBy("g").bottomK(2, "v"), "i"))
        assertEquals(listOf<Any?>(1, 3, 2, 5), values(df.groupBy("g").sortByKey("g", descending = true).topK(2, "v"), "i"))
        // a filtered view
        assertEquals(listOf<Any?>(1, 2, 5), values(df.filterDouble("v") { it > 1.0 }.groupBy("g").topK(2, "v"), "i"))
    }
}
