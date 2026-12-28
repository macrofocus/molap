/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.csv.readCsv
import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.dataframe.DictionaryColumn
import org.molap.dataframe.DoubleColumn
import org.molap.dataframe.IntColumn
import org.molap.dataframe.MutableColumnStoreDataFrame
import org.molap.dataframe.column
import org.molap.dataframe.filter
import org.molap.dataframe.get
import org.molap.dataframe.groupBy
import org.molap.dataframe.sum
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class Concepts {
    private val sales = Data.sales()

    @Test
    fun keys() {
        // tag::keys[]
        // a frame is a table of values addressed by a row key and a column key
        val rows = sales.rows().toList()            // [0, 1, 2, …, 11]: the rows of a CSV file are keyed by number
        val columns = sales.columns().toList()      // [date, region, city, product, units, price]
        val city = sales.getValueAt(0, "city")      // "Zurich"
        val type = sales.getColumnClass("units")    // Int::class
        // end::keys[]
        assertEquals((0..11).toList(), rows)
        assertEquals(listOf("date", "region", "city", "product", "units", "price"), columns)
        assertEquals("Zurich", city)
        assertEquals(Int::class, type)
    }

    @Test
    fun typedKeys() {
        // tag::typed-keys[]
        val units by column<Int>()
        val price by column<Double>()

        val first = sales.getValueAt(0, units.key)              // read by the name of the key
        val revenue = sales[units].zip(sales[price]) { u, p -> u * p }.sum()
        // end::typed-keys[]
        assertEquals(3, first)
        assertEquals(sales.rows().sumOf { (sales.getValueAt(it, "units") as Int) * (sales.getValueAt(it, "price") as Double) }, revenue)
    }

    @Test
    fun columnStore() {
        // tag::column-store[]
        val store = ColumnStoreDataFrame.readCsv(Data.salesCsv)
        val units = store.dataColumn("units")     // an IntColumn: the numbers held unboxed in an IntArray
        val price = store.dataColumn("price")     // a DoubleColumn
        val city = store.dataColumn("city")       // a DictionaryColumn: each distinct string held once
        // end::column-store[]
        assertIs<IntColumn>(units)
        assertIs<DoubleColumn>(price)
        val cities = assertIs<DictionaryColumn<*>>(city)
        assertEquals(listOf("Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Lucerne"), cities.dictionary)
    }

    @Test
    fun liveViews() {
        // tag::live-views[]
        val table = MutableColumnStoreDataFrame(ColumnStoreDataFrame.readCsv(Data.salesCsv))

        // views: nothing is copied, each reads from the table it was made of
        val zurich = table.filter { it["city"] == "Zurich" }
        val byRegion = table.groupBy("region").sum("units")

        var changes = 0
        zurich.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) { changes++ }
        })

        table.setValueAt(1, "city", "Zurich")     // a sale of Geneva moved to Zurich
        table.setValueAt(0, "units", 13)          // 13 laptops sold rather than 3

        println(zurich.rowCount)                  // 4 rather than 3: the filter follows its source
        println(byRegion.getValueAt(0, "units"))  // East: 25 units rather than 15
        // end::live-views[]
        assertEquals(4, zurich.rowCount)
        assertEquals(2, changes)
        assertEquals("East", byRegion.getValueAt(0, "region"))
        assertEquals(25.0, (byRegion.getValueAt(0, "units") as Number).toDouble())
    }
}
