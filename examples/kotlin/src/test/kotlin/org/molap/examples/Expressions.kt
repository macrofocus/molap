/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.dataframe.WrappedDataFrame
import org.molap.dataframe.add
import org.molap.dataframe.filter
import org.molap.dataframe.rename
import org.molap.expression.ExpressionCalculatedColumn
import org.molap.expression.ExpressionParser
import org.molap.expression.ParseException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class Expressions {
    private val sales = Data.sales()

    @Test
    fun calculatedColumns() {
        // tag::expression-columns[]
        val df = WrappedDataFrame(sales).apply {
            addOriginalColumns()
            addDerivedColumn(
                ExpressionCalculatedColumn("revenue", "units * price"),
                ExpressionCalculatedColumn("size", "IF units >= 5 THEN 'large' ELSE 'small'"),
                ExpressionCalculatedColumn("label", "UPPER(LEFT(city, 3)) + '-' + product"),
            )
        }
        println(df.getValueAt(0, "revenue"))    // 3600.0
        println(df.getValueAt(1, "size"))       // large
        println(df.getValueAt(0, "label"))      // ZUR-Laptop
        // end::expression-columns[]
        assertEquals(3600.0, df.getValueAt(0, "revenue"))
        assertEquals("large", df.getValueAt(1, "size"))
        assertEquals("ZUR-Laptop", df.getValueAt(0, "label"))
        assertEquals(Double::class, df.getColumnClass("revenue"))
        assertEquals(String::class, df.getColumnClass("size"))
    }

    @Test
    fun operators() {
        // tag::operators[]
        val df = WrappedDataFrame(sales).apply {
            addOriginalColumns()
            addDerivedColumn(
                ExpressionCalculatedColumn("discounted", "ROUND(price * 0.9)"),
                ExpressionCalculatedColumn("eastern big", "region = 'East' AND units > 4"),
                ExpressionCalculatedColumn("power", "2 ^ 10 + (7 % 4)"),
                ExpressionCalculatedColumn("row", "ROW() + 1"),             // the position of the row, from 0
            )
        }
        // end::operators[]
        assertEquals(1080.0, (df.getValueAt(0, "discounted") as Number).toDouble())
        assertEquals(listOf(false, false, true, false, false, true), (0..5).map { df.getValueAt(it, "eastern big") })
        assertEquals(1027.0, (df.getValueAt(0, "power") as Number).toDouble())
        assertEquals(12, df.getValueAt(11, "row"))
    }

    @Test
    fun fieldNames() {
        // tag::field-names[]
        val df = WrappedDataFrame(sales.rename("price" to "unit price")).apply {
            addOriginalColumns()
            // a name with spaces, or one that clashes with a keyword, in brackets
            addDerivedColumn(ExpressionCalculatedColumn("revenue", "units * [unit price]"))
            // a calculated column can use another
            addDerivedColumn(ExpressionCalculatedColumn("big", "revenue > 5000"))
        }
        val big = df.filter { it["big"] == true }
        // end::field-names[]
        assertEquals(listOf(1, 8), big.rows().toList())
    }

    @Test
    fun followsChanges() {
        // tag::expression-change[]
        val revenue = ExpressionCalculatedColumn<Int, String, Any?>("revenue", "units * price")
        val df = WrappedDataFrame(sales).apply { addOriginalColumns(); addDerivedColumn(revenue) }

        revenue.expressionString = "units * price * 1.081"     // with VAT: computed again
        // end::expression-change[]
        assertEquals(3600.0 * 1.081, df.getValueAt(0, "revenue") as Double, 1e-9)
    }

    @Test
    fun errors() {
        // tag::parse-errors[]
        val error = assertFailsWith<ParseException> { ExpressionParser.parse("units * * price") }
        println(error.position)                 // where in the text it failed

        // a calculated column with a mistake: its values are null and the error is kept
        val broken = ExpressionCalculatedColumn<Int, String, Any?>("broken", "units *")
        println(broken.parseError?.message)
        // end::parse-errors[]
        assertEquals(8, error.position)
        assertNotNull(broken.parseError)
    }

    @Test
    fun sqlForms() {
        // tag::sql-forms[]
        // filter and add evaluate an expression over whole columns
        val chosen = sales.filter("city IN ('Zurich', 'Basel') AND units BETWEEN 3 AND 8 AND product NOT LIKE 'Lap%'")
        val sized = sales.add("size", "CASE WHEN units >= 8 THEN 'large' WHEN units >= 4 THEN 'medium' ELSE 'small' END")
        val priced = sales.filter("price IS NOT NULL AND city ILIKE 'z%'")
        // end::sql-forms[]
        assertEquals(listOf<Any?>(7, 5, 8), chosen.valuesOf("units"))
        assertEquals(listOf<Any?>("small", "large", "medium", "medium"), sized.valuesOf("size").take(4))
        assertEquals(3, priced.rowCount)
    }

    @Test
    fun textAndDates() {
        // tag::text-dates[]
        // dates as ISO text (as read from CSV), LocalDate, LocalDateTime or Instant
        val df = sales
            .add("month", "MONTH(date)")                                // 1
            .add("weekday", "WEEKDAY(date)")                            // 1 for Monday … 7 for Sunday
            .add("week start", "DATE_TRUNC('week', date)")              // 2026-01-05
            .add("days to March", "DATE_DIFF('day', date, '2026-03-01')")   // 55
            .add("short", "REGEXP_EXTRACT(city, '^[A-Z][a-z]{2}')")     // Zur
            .add("phone", "CONTAINS(product, 'hone')")                  // false
            .add("area", "COALESCE(NULLIF(region, 'North'), 'elsewhere')")
        // end::text-dates[]
        val row = listOf("month", "weekday", "week start", "days to March", "short", "phone", "area").map { df.getValueAt(0, it) }
        assertEquals(listOf<Any?>(1, 1, "2026-01-05", 55L, "Zur", false, "East"), row)
        assertEquals("elsewhere", df.getValueAt(8, "area"))
        assertEquals(true, df.getValueAt(1, "phone"))
    }
}
