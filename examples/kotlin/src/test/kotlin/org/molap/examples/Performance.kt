/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.csv.readCsv
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.addComputed
import org.molap.dataframe.cache
import org.molap.dataframe.columnSlice
import org.molap.dataframe.filter
import org.molap.dataframe.filterDouble
import org.molap.dataframe.forEachDouble
import org.molap.dataframe.getDouble
import org.molap.dataframe.mapInParallel
import org.molap.dataframe.sortBy
import org.molap.dataframe.sum
import org.molap.dataframe.toColumnStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class Performance {
    private val sales = Data.sales()

    @Test
    fun columnStore() {
        // tag::column-store[]
        // read into a column store: numbers unboxed, strings in dictionaries
        val store = ColumnStoreDataFrame.readCsv(Data.salesCsv)
        // a chain of views copied into a column store of its own, when it is read often
        val sorted = store.filter { it["region"] == "West" }.sortBy("units").toColumnStore()
        // end::column-store[]
        assertEquals(4, sorted.rowCount)
        assertIs<DoubleColumn>(sorted.dataColumn("price"))
    }

    @Test
    fun columnsAtOnce() {
        // tag::whole-columns[]
        // slow: a row object per row, values boxed
        val slow = sales.filter { it.double("price") < 1000.0 }
        // fast: the column read as an array of doubles
        val fast = sales.filterDouble("price") { it < 1000.0 }

        // the same for computed columns: a lambda per row, or an expression over whole columns
        val revenue = sales.addComputed("revenue") { col("units") * col("price") }
        // end::whole-columns[]
        assertEquals(slow.rows().toList(), fast.rows().toList())
        assertEquals(37_600.0, revenue.sum("revenue"))
    }

    @Test
    fun unboxed() {
        // tag::unboxed[]
        // read cells without boxing them
        var total = 0.0
        for (row in sales.rows()) total += sales.getDouble(row, "price")

        // or the column's slice: its array, and the addresses of the rows of the view
        sales.columnSlice("price")?.forEachDouble { _, price -> total += price }
        // end::unboxed[]
        assertEquals(2 * 9490.0, total)
    }

    @Test
    fun caching() {
        // tag::cache[]
        // a view computes again from its source when read; cache() keeps its values until the source changes
        val expensive = sales.filter { (it["city"] as String).startsWith("L") }.cache()
        // end::cache[]
        assertEquals(listOf(4, 9, 10), expensive.rows().toList())
    }

    @Test
    fun parallel() {
        // tag::parallel[]
        // independent work per item, in parallel on the JVM (one after the other in JS and Wasm)
        val totals = listOf("Laptop", "Phone", "Tablet").mapInParallel { product ->
            sales.filter { it["product"] == product }.sum("units")
        }
        // end::parallel[]
        assertEquals(listOf(8.0, 32.0, 15.0), totals)
    }
}
