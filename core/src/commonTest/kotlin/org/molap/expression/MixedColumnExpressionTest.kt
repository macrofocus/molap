/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.filter
import org.molap.sql.SqlContext
import org.molap.subset.SubsetDataFrame
import kotlinx.datetime.LocalDate
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The comparisons of a column of numbers and texts: one of a number with a text failed, which left the row out of `IN` and of
 * `!=` too, and in JavaScript found them equal.
 */
class MixedColumnExpressionTest {
    private val values = listOf(5, "a", null, 10.0, "5", true, Double.NaN, "b")
    private val frame = columnStoreOf(
        "m" to dataColumnOf(Any::class, values),
        "i" to dataColumnOf(Int::class, List(values.size) { it }),
        "s" to dataColumnOf(String::class, List(values.size) { it.toString() }),
    )

    private fun kept(expression: String): List<Any?> = frame.filter(expression).rows().map { values[it] }.toList()

    @Test
    fun equality() {
        assertEquals(listOf<Any?>(5), kept("m = 5"))
        assertEquals(listOf<Any?>("5"), kept("m = '5'"))
        assertEquals(listOf<Any?>(true), kept("m = TRUE"))
        assertEquals(listOf("a", 10.0, "5", true, Double.NaN, "b"), kept("m != 5 AND m IS NOT NULL"))
        assertEquals(listOf(5, 10.0, "5", true, Double.NaN, "b"), kept("m != 'a' AND m IS NOT NULL"))
        assertEquals(listOf(5, "a"), kept("m IN (5, 'a')"))
        assertEquals(listOf(10.0, "5", true, Double.NaN, "b"), kept("m NOT IN (5, 'a')"))
        assertEquals(listOf(5, "a", 10.0, "5", Double.NaN, "b"), kept("m NOT IN (TRUE)"))
    }

    @Test
    fun order() {
        assertEquals(listOf<Any?>("a", "5", true, "b"), kept("m > 10 AND NOT ISNAN(m)"))
        assertEquals(listOf<Any?>("a", "5", true, "b"), kept("m > 10 AND NOT IS_NAN(m)"))
        assertEquals(listOf<Any?>(5, 10.0, "5", true), kept("m < 'a' AND m IS NOT NULL"))
        assertEquals(listOf<Any?>(10.0, "5", true), kept("m BETWEEN 6 AND '6'"))
        assertEquals(listOf<Any?>("a", "5", true, "b"), kept("m NOT BETWEEN 5 AND 10 AND NOT ISNAN(m)"))
    }

    /** A column of numbers and a text have no order: no row, rather than all of them for `<`. */
    @Test
    fun columnsOfOneType() {
        for (operation in listOf("<", "<=", ">", ">=", "=")) {
            assertEquals(emptyList(), kept("i $operation '3'"), operation)
            assertEquals(emptyList(), kept("s $operation 3"), operation)
            assertEquals(emptyList(), kept("s $operation TRUE"), operation)
        }
        assertEquals(values.size, kept("i != '3'").size)
        assertEquals(emptyList(), kept("i IN ('3')"))
        assertEquals(emptyList(), kept("i BETWEEN '0' AND '9'"))
        assertEquals(emptyList(), kept("i BETWEEN 2 AND '9'"))
        assertEquals(emptyList(), kept("i NOT BETWEEN 2 AND '9'"))
        assertEquals(emptyList(), kept("s BETWEEN 2 AND '9'"))
        assertEquals(3, kept("i < 3").size)
        assertEquals(1, kept("s = '3'").size)
    }

    /** A row whose value is missing is in no comparison of SQL, whatever the other column holds. */
    @Test
    fun missingNumbersInSql() {
        val table = columnStoreOf(
            "i" to dataColumnOf(Int::class, listOf(1, 2, null, 4)),
            "m" to dataColumnOf(Any::class, listOf(5, "a", 7, null)),
            "n" to dataColumnOf(Number::class, listOf(1, 2.5, null, 3)),
        )
        val sql = SqlContext().register("t", table)
        fun rows(condition: String): List<Any?> = sql.execute("SELECT i FROM t WHERE $condition").let { r -> r.rows().map { r.getValueAt(it, "i") }.toList() }
        assertEquals(listOf<Any?>(1, 2), rows("i < m"))
        assertEquals(listOf<Any?>(1, 2), rows("i <> m"))
        assertEquals(listOf<Any?>(1, 2), rows("m > i"))
        assertEquals(listOf<Any?>(1, 2, 4), rows("i <> 'a'"))
        assertEquals(listOf<Any?>(1), rows("n < 2"))
        assertEquals(listOf<Any?>(2, 4), rows("i >= 2"))
        assertEquals(emptyList(), rows("i < 'a'"))
        assertEquals(listOf<Any?>(1, 2), rows("i < NULLIF(m, 3)"))
        assertEquals(listOf<Any?>(1, 2), rows("i <> NULLIF(m, 3)"))
        assertEquals(listOf<Any?>(1, 2), rows("i < (m)"))
        assertEquals(listOf<Any?>(2, 4), rows("t.i BETWEEN 1 + 1 AND 4"))
        assertEquals(listOf<Any?>(2, 4), rows("i NOT BETWEEN -1 AND 1"))
        assertEquals(listOf<Any?>(1, 4), rows("i IN (1, 4)"))
    }

    /** NULL in a branch does not make the dates of the other one values of no one type. */
    @Test
    fun branchesWithoutValues() {
        val table = columnStoreOf(
            "i" to dataColumnOf(Int::class, listOf(1, 2, null, 4)),
            "day" to dataColumnOf(LocalDate::class, List(4) { LocalDate(2026, it + 1, 1) }),
        )
        fun rows(expression: String): List<Int> = table.filter(expression).rows().toList()
        // a text is compared with a date as one
        assertEquals(listOf(0, 1), rows("(IF i > 0 THEN day ELSE NULL) IS NOT NULL AND (IF i > 0 THEN day ELSE NULL) < '2026-02-15'"))
        assertEquals(emptyList(), rows("(IF i > 1 THEN NULL ELSE i) BETWEEN 1 AND '3'"))
        assertEquals(listOf(0, 1), rows("(IF i > 0 THEN day ELSE NULL) BETWEEN TO_DATE('2026-01-01') AND TO_DATE('2026-02-01')"))
        // Numbers and texts
        assertEquals(listOf(0, 1), rows("(IF i > 2 THEN 'x' ELSE i) BETWEEN 1 AND 'a'"))
        val sql = SqlContext().register("t", table)
        for ((case, expected) in listOf(
            "WHEN i > 0 THEN day ELSE NULL" to listOf(1, 2), "WHEN i = 1 THEN NULL ELSE day" to listOf(2),
            "WHEN i = 1 THEN NULL WHEN i > 1 THEN day" to listOf(2), "WHEN i > 1 THEN day" to listOf(2),
        )) {
            val result = sql.execute("SELECT i FROM t WHERE CASE $case END < '2026-02-15'")
            assertEquals(expected, result.rows().map { result.getValueAt(it, "i") }.toList(), case)
        }
    }

    private interface Shape : Comparable<Shape> {
        val area: Int
        override fun compareTo(other: Shape): Int = area.compareTo(other.area)
    }

    private class Circle(override val area: Int) : Shape

    private class Square(override val area: Int) : Shape

    /** Values of several classes with one order of their own, in columns of one type. */
    @Test
    fun oneOrderOfSeveralClasses() {
        val table = columnStoreOf(
            "a" to dataColumnOf(Shape::class, listOf(Circle(4), Circle(1), Square(3), Square(9), null)),
            "b" to dataColumnOf(Shape::class, listOf(Square(4), Circle(1), Circle(3), Circle(2), null)),
        )
        fun rows(expression: String): List<Int> = table.filter("$expression AND a IS NOT NULL").rows().toList()
        assertEquals(listOf(0, 1, 2), rows("a = b"))
        assertEquals(listOf(3), rows("a != b"))
        assertEquals(listOf(0, 1, 2), rows("a IN (b)"))
        assertEquals(listOf(3), rows("a NOT IN (b)"))
        assertEquals(listOf(0, 1, 2), rows("a <= b AND a >= b"))
        assertEquals(listOf(3), rows("NULLIF(a, b) IS NOT NULL"))
    }

    /** The clause of the values chosen in a column says the rows kept. */
    @Test
    fun valuesChosen() {
        val random = Random(3)
        val subset = SubsetDataFrame<Int, String, Any?>(frame)
        val dimension = subset.getCategoricalDimension("m")
        // No literal says NaN
        val choices = values.filter { !(it is Double && it.isNaN()) }
        repeat(60) {
            dimension.inverseFilter = random.nextBoolean()
            dimension.filterExactIterable(choices.shuffled(random).take(random.nextInt(1, 5)))
            val expression = subset.expression!!
            assertEquals(subset.rows().toList(), frame.filter(expression).rows().toList(), expression)
        }
    }
}
