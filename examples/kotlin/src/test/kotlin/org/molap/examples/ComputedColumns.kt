/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.add
import org.molap.dataframe.addComputed
import org.molap.dataframe.column
import org.molap.dataframe.convert
import org.molap.dataframe.get
import org.molap.dataframe.insert
import org.molap.dataframe.replace
import org.molap.dataframe.rowSum
import org.molap.dataframe.sum
import org.molap.dataframe.update
import org.molap.csv.readCsv
import kotlin.test.Test
import kotlin.test.assertEquals

class ComputedColumns {
    private val sales = Data.sales()

    @Test
    fun lambda() {
        // tag::add-lambda[]
        val withRevenue = sales.add("revenue") { it.int("units") * it.double("price") }
        println(withRevenue.getValueAt(0, "revenue"))      // 3600.0
        // end::add-lambda[]
        assertEquals(3600.0, withRevenue.getValueAt(0, "revenue"))
        assertEquals(Double::class, withRevenue.getColumnClass("revenue"))
    }

    @Test
    fun typed() {
        // tag::add-typed[]
        val units by column<Int>()
        val price by column<Double>()
        val revenue by column<Double>()

        val df = sales.add(revenue) { it[units] * it[price] }
        val total: Double = df[revenue].sum()
        // end::add-typed[]
        assertEquals(37_600.0, total)
    }

    @Test
    fun several() {
        // tag::add-several[]
        val df = sales.add {
            column("revenue") { it.int("units") * it.double("price") }
            column("label") { "${it["product"]} in ${it["city"]}" }
        }
        // end::add-several[]
        assertEquals("Laptop in Zurich", df.getValueAt(0, "label"))
    }

    @Test
    fun columnExpression() {
        // tag::add-computed[]
        // computed a whole column at a time, from the arrays of the columns (no row objects, no boxing)
        val df = sales.addComputed("revenue") { col("units") * col("price") }
        println(df.sum("revenue"))                         // 37600.0
        // end::add-computed[]
        assertEquals(37_600.0, df.sum("revenue"))
    }

    @Test
    fun insertReplace() {
        // tag::insert-replace[]
        val first = sales.insert("id", at = 0) { it.index + 1 }
        val cents = sales.replace("price").with("cents") { (it.double("price") * 100).toLong() }
        val doubled = sales.update("units").with { _, units -> (units as Int) * 2 }
        val asDouble = sales.convert("units").to<Double>()
        // end::insert-replace[]
        assertEquals("id", first.columns().first())
        assertEquals(120_000L, cents.getValueAt(0, "cents"))
        assertEquals(6, doubled.getValueAt(0, "units"))
        assertEquals(Double::class, asDouble.getColumnClass("units"))
    }

    @Test
    fun rowStatistics() {
        // tag::row-statistics[]
        val scores = org.molap.dataframe.dataFrameOf("name", "q1", "q2", "q3")(
            "Ada", 7, 9, 8,
            "Alan", 6, null, 9,
        )
        val totals = scores.add("total") { it.rowSum("q1", "q2", "q3") }
        // end::row-statistics[]
        assertEquals(listOf(24.0, 15.0), totals.valuesOf("total"))
    }

    @Test
    fun followsChanges() {
        // tag::computed-live[]
        val table = MutableColumnStoreDataFrame(ColumnStoreDataFrame.readCsv(Data.salesCsv))
        val df = table.addComputed("revenue") { col("units") * col("price") }

        table.setValueAt(0, "units", 4)
        println(df.getValueAt(0, "revenue"))               // 4800.0: computed again
        // end::computed-live[]
        assertEquals(4800.0, df.getValueAt(0, "revenue"))
    }
}
