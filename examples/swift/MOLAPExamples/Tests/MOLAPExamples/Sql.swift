// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import MOLAP
import Testing

@Suite struct Sql {
    let sales: DataFrame

    init() throws {
        sales = try MOLAPExamples.sales()
    }

    @Test func query() throws {
        // tag::sql-query[]
        // the frame is the table "self"
        let byCity = try sales.sql("""
            SELECT city, SUM(units) AS units, SUM(units * price) AS revenue
            FROM self
            GROUP BY city
            ORDER BY revenue DESC
            """)
        // city     | units | revenue
        // Zurich   | 15    | 10550.0
        // Geneva   | 16    | 9380.0
        // Basel    | 10    | 7600.0
        // Lausanne | 6     | 5000.0
        // Bern     | 5     | 3120.0
        // Lucerne  | 3     | 1950.0
        // end::sql-query[]
        #expect(byCity.columns == ["city", "units", "revenue"])
        #expect(try byCity.strings("city") == ["Zurich", "Geneva", "Basel", "Lausanne", "Bern", "Lucerne"])
        #expect(try byCity.dtype("units") == .i64)
        #expect(try byCity.column("units", as: Int.self) == [15, 16, 10, 6, 5, 3])
        #expect(try byCity.doubles("revenue") == [10550, 9380, 7600, 5000, 3120, 1950])
    }

    @Test func context() throws {
        // tag::sql-context[]
        let cantons = try DataFrame([
            "city": ["Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Lucerne"],
            "canton": ["ZH", "GE", "BE", "VD", "BS", "LU"],
            "population": [1_620_000, 520_000, 1_060_000, 840_000, 200_000, 420_000],
        ])
        // frames registered under names, kept by the context; it is released with its last reference
        let sql = try SQLContext()
            .register(sales, as: "sales")
            .register(cantons, as: "cantons")
        print(sql.tables) // ["sales", "cantons"]

        let orders = try sql.execute("SELECT region, COUNT(*) AS orders FROM sales GROUP BY region ORDER BY region")
        // region  | orders
        // Central | 3
        // East    | 3
        // North   | 2
        // West    | 4
        // end::sql-context[]
        #expect(sql.tables == ["sales", "cantons"])
        #expect(try orders.strings("region") == ["Central", "East", "North", "West"])
        #expect(try orders.column("orders", as: Int.self) == [3, 3, 2, 4])

        // tag::sql-join[]
        let top = try sql.execute("""
            SELECT c.canton, SUM(s.units * s.price) AS revenue
            FROM sales s JOIN cantons c ON s.city = c.city
            GROUP BY c.canton
            ORDER BY revenue DESC
            LIMIT 3
            """)
        // canton | revenue
        // ZH     | 10550.0
        // GE     | 9380.0
        // BS     | 7600.0
        // end::sql-join[]
        #expect(try top.strings("canton") == ["ZH", "GE", "BS"])
        #expect(try top.doubles("revenue") == [10550, 9380, 7600])
    }
}
