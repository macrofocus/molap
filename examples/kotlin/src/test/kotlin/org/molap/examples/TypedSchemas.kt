/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.dataframe.ColumnName
import org.molap.dataframe.ColumnSchema
import org.molap.dataframe.cast
import org.molap.dataframe.convertTo
import org.molap.dataframe.dataFrameOf
import org.molap.dataframe.filter
import org.molap.dataframe.get
import org.molap.dataframe.rename
import org.molap.dataframe.schema
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// tag::schema[]
// molap-ksp generates SaleSchema (a typed key per property) and toSaleList() (the rows as Sales)
@ColumnSchema
interface Sale {
    val city: String
    val product: String
    val units: Int
    val price: Double

    @ColumnName("sold on")
    val date: String?
}
// end::schema[]

class TypedSchemas {
    private val sales = Data.sales().rename("date" to "sold on")

    @Test
    fun castAndFilter() {
        // tag::cast[]
        val typed = sales.cast(SaleSchema)                 // checks the columns, their classes and nulls
        val big = typed.filter { it[SaleSchema.units] >= 5 }
        val units: Int = big[SaleSchema.units].at(0)       // typed reads, no casts
        // end::cast[]
        assertEquals(10, units)
        assertEquals(5, big.rowCount)
    }

    @Test
    fun rowsAsObjects() {
        // tag::to-list[]
        val list: List<Sale> = sales.toSaleList()
        val revenue = list.sumOf { it.units * it.price }   // 37600.0
        // end::to-list[]
        assertEquals(37_600.0, revenue)
    }

    @Test
    fun convert() {
        // tag::convert-to[]
        // numbers given as text converted, a missing nullable column added
        val loose = dataFrameOf("city", "product", "units", "price")("Bern", "Phone", "2", 650)
        val sale = loose.convertTo(SaleSchema).toSaleList().single()
        // end::convert-to[]
        assertEquals(2, sale.units)
        assertEquals(650.0, sale.price)
        assertEquals(null, sale.date)
    }

    @Test
    fun mismatch() {
        // tag::schema-mismatch[]
        println(sales.schema())                            // the schema of any frame, inferred
        assertFailsWith<IllegalArgumentException> {
            dataFrameOf("city", "units")("Bern", "many").cast(SaleSchema)
        }
        // end::schema-mismatch[]
    }
}
