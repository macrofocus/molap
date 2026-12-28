/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

// tag::complete[]
import org.molap.csv.readCsv
import org.molap.dataframe.*
import org.molap.sql.sql

/** The revenue of each city, the largest first, of a CSV text with the columns city, units and price. */
fun revenueByCity(csv: String): DataFrame<*, String, *> =
    DataFrame.readCsv(csv)
        .filter("units >= 3")
        .add("revenue", "units * price")
        .groupBy("city").aggregate {
            sum("revenue")
            count("orders")
        }
        .sortByDescending("revenue")

fun main() {
    val csv = "city,units,price\nZurich,3,1200.0\nGeneva,10,650.0\nZurich,7,650.0\nBern,1,1200.0"
    val cities = revenueByCity(csv)
    println(cities.toText())

    // the same in SQL, the frame being the table "self"
    val same = DataFrame.readCsv(csv).sql(
        "SELECT city, SUM(units * price) AS revenue, COUNT(*) AS orders FROM self WHERE units >= 3 GROUP BY city ORDER BY revenue DESC"
    )
    println(same.toText())
}
// end::complete[]

/** A whole program, imports included, for the documentation of coding agents (src/docs/llms). */
class CompleteProgram {
    @Test
    fun revenue() {
        val cities = revenueByCity("city,units,price\nZurich,3,1200.0\nGeneva,10,650.0\nZurich,7,650.0\nBern,1,1200.0")
        assertEquals(listOf("city", "revenue", "orders"), cities.columns().toList())
        assertEquals(listOf<Any?>("Zurich", "Geneva"), cities.valuesOf("city"))
        assertEquals(listOf<Any?>(8150.0, 6500.0), cities.valuesOf("revenue"))
        assertEquals(listOf<Any?>(2, 1), cities.valuesOf("orders"))
        assertContains(cities.toText(), "Zurich")
        main()
    }
}
