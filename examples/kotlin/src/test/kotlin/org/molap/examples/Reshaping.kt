/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.concat
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.dataFrameOf
import org.molap.dataframe.explode
import org.molap.dataframe.gather
import org.molap.dataframe.groupBy
import org.molap.dataframe.hconcat
import org.molap.dataframe.implode
import org.molap.dataframe.intColumnOf
import org.molap.dataframe.merge
import org.molap.dataframe.pivot
import org.molap.dataframe.pivotCounts
import org.molap.dataframe.select
import org.molap.dataframe.split
import org.molap.dataframe.toDummies
import org.molap.dataframe.transpose
import kotlin.test.Test
import kotlin.test.assertEquals

class Reshaping {
    private val sales = Data.sales()

    @Test
    fun pivots() {
        // tag::pivot[]
        // a row per region, a column per product, the units sold
        val wide = sales.groupBy("region").pivot("product").sum("units")
        // region  | Laptop | Phone | Tablet
        // East    | 3      | 7     | 5
        // West    | 2      | 14    | 6
        // Central | 1      | 3     | 4
        // North   | 2      | 8     |
        val counts = sales.groupBy("region").pivotCounts("product")
        // end::pivot[]
        assertEquals(listOf("region", "Laptop", "Phone", "Tablet"), wide.columns().toList())
        assertEquals(listOf(14.0, 8.0), listOf(wide.valuesOf("Phone")[1], wide.valuesOf("Phone")[3]))
        assertEquals(listOf(1, 1, 1, 1), counts.valuesOf("Laptop"))
        assertEquals(null, wide.valuesOf("Tablet")[3])
    }

    @Test
    fun gatherLong() {
        // tag::gather[]
        val wide = dataFrameOf("city", "2025", "2026")("Zurich", 10, 12, "Bern", 4, 6)
        val long = wide.gather("2025", "2026", key = "year", value = "units")
        // city   | year | units
        // Zurich | 2025 | 10
        // Zurich | 2026 | 12
        // Bern   | 2025 | 4
        // Bern   | 2026 | 6
        // end::gather[]
        assertEquals(listOf("city", "year", "units"), long.columns().toList())
        assertEquals(listOf(10, 12, 4, 6), long.valuesOf("units"))
    }

    @Test
    fun explodeImplode() {
        // tag::explode[]
        val tagged = columnStoreOf(
            "product" to dataColumnOf("Laptop", "Phone"),
            "tags" to dataColumnOf(List::class, listOf(listOf("work", "travel"), listOf("travel"))),
        )
        val exploded = tagged.explode("tags")         // a row per tag
        val back = exploded.implode("tags")           // a list per product again
        // end::explode[]
        assertEquals(listOf("work", "travel", "travel"), exploded.valuesOf("tags"))
        assertEquals(listOf(listOf("work", "travel"), listOf("travel")), back.valuesOf("tags"))
    }

    @Test
    fun splitMerge() {
        // tag::split-merge[]
        val people = dataFrameOf("name")("Ada Lovelace", "Alan Turing")
        val split = people.split("name", " ", "first", "last")
        val merged = split.merge("last", "first", into = "name")                    // "Lovelace, Ada"
        val initials = split.merge("first", "last", into = "initials") { it.joinToString("") { v -> "${v.toString()[0]}." } }
        // end::split-merge[]
        assertEquals(listOf("Ada", "Alan"), split.valuesOf("first"))
        assertEquals(listOf("Lovelace, Ada", "Turing, Alan"), merged.valuesOf("name"))
        assertEquals(listOf("A.L.", "A.T."), initials.valuesOf("initials"))
    }

    @Test
    fun transposeConcat() {
        // tag::transpose-concat[]
        val january = columnStoreOf("city" to dataColumnOf("Zurich"), "units" to intColumnOf(15))
        val february = columnStoreOf("city" to dataColumnOf("Basel"), "units" to intColumnOf(10))
        val both = january.concat(february)            // the rows of one after the other

        val flipped = both.transpose()                 // rows become columns
        // end::transpose-concat[]
        assertEquals(2, both.rowCount)
        assertEquals("Basel", flipped.getValueAt("city", 1))
    }

    @Test
    fun sideBySide() {
        // tag::hconcat[]
        val places = sales.select("city", "product")
        val amounts = sales.select("units", "price")
        val both = places.hconcat(amounts)          // the columns of both, side by side: as many rows
        // end::hconcat[]
        assertEquals(listOf("city", "product", "units", "price"), both.columns().toList())
        assertEquals(12, both.rowCount)
    }

    @Test
    fun dummies() {
        // tag::to-dummies[]
        val oneHot = sales.select("city", "product").toDummies("product")
        // city   | product_Laptop | product_Phone | product_Tablet
        // Zurich | 1              | 0             | 0
        // Geneva | 0              | 1             | 0
        // end::to-dummies[]
        assertEquals(listOf("city", "product_Laptop", "product_Phone", "product_Tablet"), oneHot.columns().toList())
        assertEquals(listOf<Any?>(1, 0, 0), listOf("product_Laptop", "product_Phone", "product_Tablet").map { oneHot.getValueAt(0, it) })
    }
}
