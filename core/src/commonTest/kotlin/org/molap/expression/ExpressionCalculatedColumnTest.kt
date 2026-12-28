/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.expression

import org.molap.dataframe.DataFrame
import org.molap.dataframe.WrappedDataFrame
import org.molap.dataframe.toDataFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExpressionCalculatedColumnTest {
    private data class Item(val name: String, val price: Double, val quantity: Int, val inStock: Boolean, val note: String?)

    private val items = listOf(
        Item("apple", 1.5, 4, true, null),
        Item("pear", 2.0, 0, false, "seasonal"),
        Item("plum", 0.5, 10, true, "ripe"),
    )

    private fun wrapped(): WrappedDataFrame<Item, String, Any?> {
        val dataFrame: DataFrame<Item, String, Any?> = items.toDataFrame {
            "name" to { name }
            "unit price" to { price }
            "quantity" to { quantity }
            "inStock" to { inStock }
            "note" to { note }
        }
        return WrappedDataFrame(dataFrame).apply { addOriginalColumns() }
    }

    @Test
    fun valuesAndTypes() {
        val df = wrapped()
        val total = ExpressionCalculatedColumn<Item, String, Any?>("total", "[unit price] * quantity")
        val label = ExpressionCalculatedColumn<Item, String, Any?>("label", "UPPER(name) + ' x' + quantity")
        val available = ExpressionCalculatedColumn<Item, String, Any?>("available", "inStock AND quantity > 0")
        val doubled = ExpressionCalculatedColumn<Item, String, Any?>("doubled", "quantity * 2")
        val rank = ExpressionCalculatedColumn<Item, String, Any?>("rank", "ROW() + 1")
        df.addDerivedColumn(total, label, available, doubled, rank)

        assertEquals(Double::class, df.getColumnClass("total"))
        assertEquals(String::class, df.getColumnClass("label"))
        assertEquals(Boolean::class, df.getColumnClass("available"))
        assertEquals(Int::class, df.getColumnClass("doubled"))
        assertEquals(Int::class, df.getColumnClass("rank"))

        assertEquals(listOf(6.0, 0.0, 5.0), items.map { df.getValueAt(it, "total") })
        assertEquals(listOf("APPLE x4", "PEAR x0", "PLUM x10"), items.map { df.getValueAt(it, "label") })
        assertEquals(listOf(true, false, true), items.map { df.getValueAt(it, "available") })
        assertEquals(listOf(8, 0, 20), items.map { df.getValueAt(it, "doubled") })
        assertEquals(listOf(1, 2, 3), items.map { df.getValueAt(it, "rank") })
        assertTrue(df.columns().toList().containsAll(listOf("total", "label", "available", "doubled", "rank")))
    }

    @Test
    fun referencesOtherDerivedColumns() {
        val df = wrapped()
        df.addDerivedColumn(ExpressionCalculatedColumn("total", "[unit price] * quantity"))
        df.addDerivedColumn(ExpressionCalculatedColumn("expensive", "total > 5.5"))
        assertEquals(Boolean::class, df.getColumnClass("expensive"))
        assertEquals(listOf(true, false, false), items.map { df.getValueAt(it, "expensive") })
    }

    @Test
    fun evaluationErrorsYieldNull() {
        val df = wrapped()
        df.addDerivedColumn(ExpressionCalculatedColumn("noteLength", "LENGTH(note)"))
        assertEquals(Int::class, df.getColumnClass("noteLength"))
        assertEquals(listOf(null, 8, 4), items.map { df.getValueAt(it, "noteLength") })
    }

    @Test
    fun changingExpression() {
        val df = wrapped()
        val column = ExpressionCalculatedColumn<Item, String, Any?>("calc", "quantity + 1")
        df.addDerivedColumn(column)
        assertEquals(Int::class, df.getColumnClass("calc"))
        assertEquals(5, df.getValueAt(items[0], "calc"))

        column.expressionString = "IF inStock THEN 'yes' ELSE 'no'"
        assertEquals(String::class, df.getColumnClass("calc"))
        assertEquals(listOf("yes", "no", "yes"), items.map { df.getValueAt(it, "calc") })

        column.expressionString = "quantity +"
        assertNotNull(column.parseError)
        assertNull(column.expression)
        assertEquals(Any::class, df.getColumnClass("calc"))
        assertNull(df.getValueAt(items[0], "calc"))
    }
}
