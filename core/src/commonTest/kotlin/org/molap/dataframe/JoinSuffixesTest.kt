/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Joins with pandas' suffixes: the columns of pandas 3.1's `a.merge(b, on="id", how=…)`, `_x` and `_y`. */
class JoinSuffixesTest {
    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    private val a = columnStoreOf(
        "id" to dataColumnOf(Int::class, listOf(1, 2, 3)), "year" to dataColumnOf(Int::class, listOf(2000, 2001, 2002)),
        "area" to dataColumnOf(Double::class, listOf(1.0, 2.0, 3.0)), "name" to dataColumnOf("a", "b", "c"),
    )
    private val b = columnStoreOf(
        "id" to dataColumnOf(Int::class, listOf(2, 3, 4)), "year" to dataColumnOf(Int::class, listOf(1990, 1991, 1992)),
        "area" to dataColumnOf(Double::class, listOf(20.0, 30.0, 40.0)), "pop" to dataColumnOf(Int::class, listOf(7, 8, 9)),
    )
    private val columns = listOf("id", "year_x", "area_x", "name", "year_y", "area_y", "pop")
    private val suffixes = "_x" to "_y"

    @Test
    fun inner() {
        val m = a.innerJoin(b, "id", suffixes = suffixes)
        assertEquals(columns, m.columns().toList())
        assertEquals(listOf(2, 3), values(m, "id"))
        assertEquals(listOf(2001, 2002), values(m, "year_x"))
        assertEquals(listOf(2.0, 3.0), values(m, "area_x"))
        assertEquals(listOf(1990, 1991), values(m, "year_y"))
        assertEquals(Int::class, m.getColumnClass("year_x"))
        assertEquals(Double::class, m.getColumnClass("area_y"))
    }

    @Test
    fun left() {
        val m = a.leftJoin(b, "id", suffixes = suffixes)
        assertEquals(columns, m.columns().toList())
        assertEquals(listOf(2000, 2001, 2002), values(m, "year_x"))
        assertEquals(listOf(1.0, 2.0, 3.0), values(m, "area_x"))
        assertEquals(listOf("a", "b", "c"), values(m, "name"))
        assertEquals(listOf(null, 1990, 1991), values(m, "year_y"))
        assertEquals(listOf(null, 7, 8), values(m, "pop"))
        assertEquals(listOf(2001), (0 until m.rowCount).map { m.getValueAt(it, "year_x") }.filter { it == 2001 })
    }

    @Test
    fun rightAndFull() {
        val right = a.rightJoin(b, "id", suffixes = suffixes)
        assertEquals(columns, right.columns().toList())
        assertEquals(listOf(2, 3, 4), values(right, "id"))
        assertEquals(listOf(2001, 2002, null), values(right, "year_x"))
        assertEquals(listOf(1990, 1991, 1992), values(right, "year_y"))
        val full = a.fullJoin(b, "id", suffixes = suffixes)
        assertEquals(columns, full.columns().toList())
        assertEquals(listOf(1, 2, 3, 4), values(full, "id"))
        assertEquals(listOf(1.0, 2.0, 3.0, null), values(full, "area_x"))
        assertEquals(listOf(null, 20.0, 30.0, 40.0), values(full, "area_y"))
    }

    /** Without suffixes, a column in both fails as before; the same suffix twice cannot name them apart. */
    @Test
    fun collisions() {
        assertFailsWith<IllegalArgumentException> { a.leftJoin(b, "id").columns() }
        assertFailsWith<IllegalArgumentException> { a.leftJoin(b, "id", suffixes = "_" to "_") }
        // Other suffixes, and only the right renamed as before
        assertEquals(listOf("id", "year.l", "area.l", "name", "year.r", "area.r", "pop"), a.leftJoin(b, "id", suffixes = ".l" to ".r").columns().toList())
        assertEquals(listOf("id", "year", "area", "name", "year_y", "area_y", "pop"), a.leftJoin(b, "id", onCollision = { it + "_y" }).columns().toList())
    }
}
