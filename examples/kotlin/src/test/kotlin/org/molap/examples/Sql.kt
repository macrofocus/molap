/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.dataframe.dataFrameOf
import org.molap.dataframe.intColumnOf
import org.molap.sql.SqlContext
import org.molap.sql.SqlException
import org.molap.sql.sql
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class Sql {
    private val sales = Data.sales()

    @Test
    fun oneFrame() {
        // tag::sql-query[]
        // the frame is the table "self"
        val byCity = sales.sql(
            """
            SELECT city, SUM(units) AS units, ROUND(AVG(price), 2) AS "average price"
            FROM self
            WHERE product <> 'Laptop'
            GROUP BY city
            ORDER BY units DESC
            """
        )
        // city     | units | average price
        // Geneva   | 16    | 565.0
        // Zurich   | 12    | 565.0
        // Basel    | 8     | 650.0
        // Bern     | 4     | 480.0
        // Lausanne | 4     | 650.0
        // Lucerne  | 3     | 650.0
        // end::sql-query[]
        assertEquals(listOf("city", "units", "average price"), byCity.columns().toList())
        assertEquals(listOf("Geneva", "Zurich", "Basel", "Bern", "Lausanne", "Lucerne"), byCity.valuesOf("city"))
        assertEquals(listOf(16, 12, 8, 4, 4, 3), byCity.valuesOf("units").map { (it as Number).toInt() })
        assertEquals(565.0, (byCity.valuesOf("average price")[0] as Number).toDouble())
    }

    @Test
    fun context() {
        // tag::sql-context[]
        val cantons = columnStoreOf(
            "city" to dataColumnOf("Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Lucerne"),
            "canton" to dataColumnOf("ZH", "GE", "BE", "VD", "BS", "LU"),
            "population" to intColumnOf(1_620_000, 520_000, 1_060_000, 840_000, 200_000, 420_000),
        )
        val sql = SqlContext()
            .register("sales", sales)
            .register("cantons", cantons)
        println(sql.tables())   // [sales, cantons]
        // end::sql-context[]

        // tag::sql-join[]
        val perCapita = sql.execute(
            """
            SELECT c.canton, SUM(s.units * s.price) AS revenue,
                   SUM(s.units * s.price) / c.population AS "per inhabitant"
            FROM sales s JOIN cantons c ON s.city = c.city
            GROUP BY c.canton, c.population
            ORDER BY revenue DESC
            LIMIT 3
            """
        )
        // canton | revenue | per inhabitant
        // ZH     | 10550.0 | 0.0065…
        // GE     | 9380.0  | 0.018…
        // BS     | 7600.0  | 0.038
        // end::sql-join[]
        assertEquals(listOf("canton", "revenue", "per inhabitant"), perCapita.columns().toList())
        assertEquals(listOf("ZH", "GE", "BS"), perCapita.valuesOf("canton"))
        assertEquals(listOf(10550.0, 9380.0, 7600.0), perCapita.valuesOf("revenue").map { (it as Number).toDouble() })
        assertEquals(7600.0 / 200_000, (perCapita.valuesOf("per inhabitant")[2] as Number).toDouble(), 1e-12)
        assertEquals(listOf("sales", "cantons"), sql.tables())
    }

    @Test
    fun clauses() {
        // tag::sql-clauses[]
        val sql = SqlContext().register("sales", sales)
        // WITH, CASE, IN, LIKE, HAVING and positions in GROUP BY and ORDER BY
        val sizes = sql.execute(
            """
            WITH orders AS (
                SELECT city, units,
                       CASE WHEN units >= 5 THEN 'large' ELSE 'small' END AS size
                FROM sales
                WHERE region IN ('East', 'West') AND city NOT LIKE 'L%'
            )
            SELECT size, COUNT(*) AS orders, MEDIAN(units) AS "median units"
            FROM orders
            GROUP BY 1
            HAVING COUNT(*) > 1
            ORDER BY 1
            """
        )
        // size  | orders | median units
        // large | 4      | 6.5          (the one small order is left out by HAVING)
        // a union of two queries
        val firstAndLast = sql.execute(
            "SELECT date, city FROM sales WHERE date < '2026-01-06' UNION ALL SELECT date, city FROM sales WHERE date > '2026-02-08'"
        )
        // end::sql-clauses[]
        assertEquals(listOf("size", "orders", "median units"), sizes.columns().toList())
        assertEquals(listOf("large"), sizes.valuesOf("size"))
        assertEquals(4, (sizes.valuesOf("orders")[0] as Number).toInt())
        assertEquals(6.5, (sizes.valuesOf("median units")[0] as Number).toDouble())
        assertEquals(listOf("Zurich", "Geneva", "Lausanne", "Basel"), firstAndLast.valuesOf("city"))
    }

    @Test
    fun networks() {
        // tag::sql-networks[]
        val staff = dataFrameOf("name", "boss", "salary")(
            "Ada", null, 200,
            "Bo", "Ada", 120,
            "Cy", "Ada", 110,
            "Di", "Bo", 90,
        )
        val flights = dataFrameOf("origin", "destination", "km")(
            "ZRH", "JFK", 6326,
            "JFK", "HNL", 8020,
            "ZRH", "GVA", 230,
        )
        val sql = SqlContext().register("staff", staff).register("flights", flights)

        // the salaries of each and all those below, at any depth
        val totals = sql.execute(
            """
            SELECT d.ancestor AS name, SUM(s.salary) AS salaries
            FROM descendants(staff, 'name', 'boss', include_self => TRUE) d
            JOIN staff s ON d.descendant = s.name
            GROUP BY d.ancestor
            ORDER BY salaries DESC, name
            """
        )
        // name | salaries
        // Ada  | 520
        // Bo   | 210
        // Cy   | 110
        // Di   | 90

        // how far each airport is from Zurich
        val far = sql.execute("SELECT node, distance FROM distances(flights, 'origin', 'destination', 'ZRH', length => 'km') ORDER BY distance")
        // node | distance
        // ZRH  | 0.0
        // GVA  | 230.0
        // JFK  | 6326.0
        // HNL  | 14346.0
        // end::sql-networks[]
        assertEquals(listOf("Ada", "Bo", "Cy", "Di"), totals.valuesOf("name"))
        assertEquals(listOf(520, 210, 110, 90), totals.valuesOf("salaries").map { (it as Number).toInt() })
        assertEquals(listOf("ZRH", "GVA", "JFK", "HNL"), far.valuesOf("node"))
        assertEquals(listOf<Any?>(0.0, 230.0, 6326.0, 14346.0), far.valuesOf("distance"))
    }

    @Test
    fun recursive() {
        // tag::sql-recursive[]
        val roads = dataFrameOf("start", "end", "km")(
            "Zurich", "Olten", 65,
            "Olten", "Bern", 68,
            "Bern", "Thun", 30,
            "Olten", "Basel", 45,
        )
        // the first rows, then again and again what follows from those that came last
        val ways = roads.sql(
            """
            WITH RECURSIVE way(city, km, path) AS (
                SELECT 'Zurich', 0, 'Zurich'
                UNION ALL
                SELECT r."end", w.km + r.km, w.path || ' > ' || r."end"
                FROM self r JOIN way w ON r.start = w.city
                WHERE w.km < 1000
            )
            SELECT city, km, path FROM way ORDER BY km
            """
        )
        // city   | km  | path
        // Zurich | 0   | Zurich
        // Olten  | 65  | Zurich > Olten
        // Basel  | 110 | Zurich > Olten > Basel
        // Bern   | 133 | Zurich > Olten > Bern
        // Thun   | 163 | Zurich > Olten > Bern > Thun
        // end::sql-recursive[]
        assertEquals(listOf("Zurich", "Olten", "Basel", "Bern", "Thun"), ways.valuesOf("city"))
        assertEquals(listOf(0, 65, 110, 133, 163), ways.valuesOf("km").map { (it as Number).toInt() })
        assertEquals("Zurich > Olten > Bern > Thun", ways.valuesOf("path")[4])
    }

    @Test
    fun errors() {
        // tag::sql-errors[]
        val error = assertFailsWith<SqlException> {
            sales.sql("SELECT city, SUM(units) FROM self GROUP BY")
        }
        println(error.position)   // where in the query the fault is
        println(error.message)    // what is wrong, with the position and an excerpt of the query
        // end::sql-errors[]
        assertTrue(error.position > 0)
    }
}
