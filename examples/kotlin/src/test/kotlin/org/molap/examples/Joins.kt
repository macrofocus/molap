/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.dataframe.AsofDirection
import org.molap.dataframe.JoinType
import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.doubleColumnOf
import org.molap.dataframe.excludeJoin
import org.molap.dataframe.filterJoin
import org.molap.dataframe.fullJoin
import org.molap.dataframe.innerJoin
import org.molap.dataframe.intColumnOf
import org.molap.dataframe.joinWith
import org.molap.dataframe.leftJoin
import org.molap.dataframe.mergeAsof
import kotlin.test.Test
import kotlin.test.assertEquals

class Joins {
    private val sales = Data.sales()

    // tag::cantons[]
    val cantons = columnStoreOf(
        "city" to dataColumnOf("Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Winterthur"),
        "canton" to dataColumnOf("ZH", "GE", "BE", "VD", "BS", "ZH"),
    )
    // end::cantons[]

    @Test
    fun innerAndLeft() {
        // tag::inner-left[]
        val inner = sales.innerJoin(cantons, "city")     // Lucerne is not in the cantons: its sale left out
        val left = sales.leftJoin(cantons, "city")       // every sale, the canton of Lucerne null
        val full = sales.fullJoin(cantons, "city")       // and Winterthur, without sales
        // end::inner-left[]
        assertEquals(11, inner.rowCount)
        assertEquals(12, left.rowCount)
        assertEquals(13, full.rowCount)
        assertEquals(null, left.getValueAt(9, "canton"))
    }

    @Test
    fun semiAnti() {
        // tag::semi-anti[]
        val inCantons = sales.filterJoin(cantons, "city")       // the sales of a city in the cantons
        val elsewhere = sales.excludeJoin(cantons, "city")      // the others
        // end::semi-anti[]
        assertEquals(11, inCantons.rowCount)
        assertEquals(listOf("Lucerne"), elsewhere.valuesOf("city"))
    }

    @Test
    fun collisions() {
        // tag::collisions[]
        val targets = columnStoreOf("city" to dataColumnOf("Zurich", "Geneva"), "units" to intColumnOf(20, 15))
        // a column in both frames (other than the key) must be renamed
        val vsTarget = sales.innerJoin(targets, "city", onCollision = { "target $it" })
        // or with suffixes, as pandas
        val suffixed = sales.innerJoin(targets, "city", suffixes = "" to "_target")
        // end::collisions[]
        assertEquals(listOf("date", "region", "city", "product", "units", "price", "target units"), vsTarget.columns().toList())
        assertEquals("units_target", suffixed.columns().last())
    }

    @Test
    fun condition() {
        // tag::join-with[]
        val bands = columnStoreOf(
            "from" to doubleColumnOf(0.0, 500.0, 1000.0),
            "to" to doubleColumnOf(500.0, 1000.0, 10_000.0),
            "band" to dataColumnOf("budget", "mid", "premium"),
        )
        val banded = sales.joinWith(bands, JoinType.LEFT) { sale, band ->
            sale.double("price") >= band.double("from") && sale.double("price") < band.double("to")
        }
        // end::join-with[]
        assertEquals(listOf("premium", "mid", "mid", "budget"), banded.valuesOf("band").take(4))
    }

    @Test
    fun asof() {
        // tag::merge-asof[]
        // the exchange rate in force at the time of each trade: the last one at or before it
        val trades = columnStoreOf("minute" to intColumnOf(1, 5, 10), "chf" to doubleColumnOf(100.0, 250.0, 80.0))
        val rates = columnStoreOf("minute" to intColumnOf(0, 4, 9), "eur per chf" to doubleColumnOf(1.06, 1.07, 1.05))

        val converted = trades.mergeAsof(rates, "minute")
        val nearest = trades.mergeAsof(rates, "minute", direction = AsofDirection.NEAREST, tolerance = 1)
        // end::merge-asof[]
        assertEquals(listOf(1.06, 1.07, 1.05), converted.valuesOf("eur per chf"))
        assertEquals(listOf(1.06, 1.07, 1.05), nearest.valuesOf("eur per chf"))
    }
}
