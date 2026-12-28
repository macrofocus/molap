/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.csv.readCsv
import org.molap.dataframe.ColumnStoreBuilder
import org.molap.dataframe.DataFrame
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.dataFrameOf
import org.molap.dataframe.doubleColumnOf
import org.molap.dataframe.intColumnOf
import org.molap.dataframe.toColumnStore
import org.molap.dataframe.toDataFrame
import kotlin.test.Test
import kotlin.test.assertEquals

class CreatingFrames {
    @Test
    fun fromValues() {
        // tag::from-values[]
        val cities = dataFrameOf("city", "population", "area")(
            "Zurich", 443_037, 87.88,
            "Geneva", 209_061, 15.93,
            "Basel", 177_571, 23.91,
        )
        // end::from-values[]
        assertEquals(3, cities.rowCount)
        assertEquals(Int::class, cities.getColumnClass("population"))
        assertEquals(209_061, cities.getValueAt(1, "population"))
    }

    @Test
    fun fromColumns() {
        // tag::from-columns[]
        val cities = columnStoreOf(
            "city" to dataColumnOf("Zurich", "Geneva", "Basel"),
            "population" to intColumnOf(443_037, 209_061, 177_571),
            "area" to doubleColumnOf(87.88, 15.93, 23.91),
        )
        // end::from-columns[]
        assertEquals(listOf("city", "population", "area"), cities.columns().toList())
        assertEquals(23.91, cities.getValueAt(2, "area"))
    }

    @Test
    fun fromBuilder() {
        // tag::builder[]
        val cities = ColumnStoreBuilder("city" to String::class, "population" to Int::class, "area" to Double::class)
            .addRow("Zurich", 443_037, 87.88)
            .addRow("Geneva", 209_061, 15.93)
            .addRow("Basel", 177_571, null)        // a missing value
            .build()
        // end::builder[]
        assertEquals(3, cities.rowCount)
        assertEquals(null, cities.getValueAt(2, "area"))
    }

    @Test
    fun fromObjects() {
        // tag::from-objects[]
        data class City(val name: String, val population: Int, val area: Double)

        val list = listOf(City("Zurich", 443_037, 87.88), City("Geneva", 209_061, 15.93))

        // a view of the list: the objects are the row keys, each column a function of them
        val view = list.toDataFrame {
            column("city") { it.name }
            column("density") { it.population / it.area }
        }
        // a copy into a column store, keyed by number
        val store = view.toColumnStore()
        // end::from-objects[]
        assertEquals(list[1], view.rows().toList()[1])
        assertEquals("Geneva", view.getValueAt(list[1], "city"))
        assertEquals(443_037 / 87.88, store.getValueAt(0, "density"))
    }

    @Test
    fun fromCsv() {
        // tag::from-csv[]
        val sales = DataFrame.readCsv(Data.salesCsv)
        println(sales.columns().toList())       // [date, region, city, product, units, price]
        println(sales.rowCount)                 // 12
        // end::from-csv[]
        assertEquals(12, sales.rowCount)
        assertEquals(listOf("date", "region", "city", "product", "units", "price"), sales.columns().toList())
    }
}
