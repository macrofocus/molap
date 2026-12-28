/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.expression.ExpressionCalculatedColumn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The columns computed a whole column at a time hold the values computed row by row, and follow the changes. */
class ComputedColumnsTest {
    private fun sample(): ColumnStoreDataFrame<Int, String> =
        ColumnStoreBuilder("name" to String::class, "price" to Double::class, "qty" to Int::class)
            .addRow("a", 2.0, 3)
            .addRow("b", null, 1)
            .addRow("c", 1.5, null)
            .addRow("d", -4.0, 2)
            .build()

    private fun <C> values(df: DataFrame<*, C, *>, column: C): List<Any?> = df.readValues(column).toList()

    @Test
    fun addComputed() {
        val df = sample().addComputed("total") { col("price") * col("qty") * 2.0 + 1.0 }
        assertEquals(listOf("name", "price", "qty", "total"), df.columns().toList())
        assertEquals(Double::class, df.getColumnClass("total"))
        assertEquals(listOf(13.0, null, null, -15.0), values(df, "total"))
        assertEquals(listOf(13.0, null, null, -15.0), df.rows().map { df.getValueAt(it, "total") })
        assertEquals(-2.0, df.sum("total"))
        val f = sample().addComputed("f") { abs(col("price")) / lit(2.0) - min(col("price"), col("qty")) + sqrt(lit(4.0)) }
        assertEquals(listOf(1.0 / 1 - 2.0 + 2.0, null, null, 2.0 + 4.0 + 2.0), values(f, "f"))
        // a view: after a filter, sorted
        assertEquals(listOf(-15.0, 13.0), values(df.filter { it["qty"] != null && it["price"] != null }.sortBy("total"), "total"))
    }

    @Test
    fun computedFollowsChanges() {
        val source = MutableColumnStoreDataFrame(sample())
        val df = source.addComputed("double") { col("price") * 2.0 }
        assertEquals(listOf(4.0, null, 3.0, -8.0), values(df, "double"))
        var events = 0
        df.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) { events++ }
        })
        source.setValueAt(1, "price", 10.0)
        assertEquals(listOf(4.0, 20.0, 3.0, -8.0), values(df, "double"))
        assertEquals(1, events)
    }

    @Test
    fun rowLambdaColumnReadAtOnce() {
        val source = MutableColumnStoreDataFrame(sample())
        val df = source.add("label") { "${it["name"]}${it["qty"]}" }
        assertEquals(df.rows().map { df.getValueAt(it, "label") }, values(df, "label"))
        assertNotNull(df.columnSlice("label"))
        source.setValueAt(0, "name", "z")
        assertEquals("z3", values(df, "label")[0])
    }

    /** The calculated columns of the expression language: computed at once, the same values as row by row. */
    @Test
    fun expressionColumnsComputedAtOnce() {
        val source = MutableColumnStoreDataFrame(sample())
        val df = WrappedDataFrame(source).apply { addOriginalColumns() }
        val expressions = listOf(
            "total" to "price * qty",
            "ratio" to "qty / 2",
            "mixed" to "price + qty * 1.5",
            "label" to "UPPER(name) + ' x' + qty",
            "root" to "SQRT(ABS(price)) + ROUND(price)",
            "big" to "price > 1",
            "row" to "ROW() + 1",
            "twice" to "[total] * 2",
        )
        for ((key, text) in expressions) df.addDerivedColumn(ExpressionCalculatedColumn(key, text))
        for ((key, _) in expressions) {
            val cellByCell = df.rows().map { df.getValueAt(it, key) }
            val slice = assertNotNull(df.columnSlice(key), key)
            val atOnce = (0 until slice.size).map { slice[it] }
            // the numbers as the class of the column (a calculated Double column may compute Ints row by row)
            assertEquals(cellByCell.map { (it as? Number)?.toDouble() ?: it }, atOnce.map { (it as? Number)?.toDouble() ?: it }, key)
        }
        assertEquals(listOf(6.0, null, null, -8.0), values(df, "total"))
        assertEquals(listOf(12.0, null, null, -16.0), values(df, "twice"))
        // the source changed: computed again
        source.setValueAt(1, "price", 5.0)
        assertEquals(listOf(6.0, 5.0, null, -8.0), values(df, "total"))
        assertEquals(10.0, values(df, "twice")[1])
        assertNull(values(df, "total")[2])
    }
}
