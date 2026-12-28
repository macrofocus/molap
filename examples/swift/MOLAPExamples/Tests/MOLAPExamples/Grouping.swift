// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import MOLAP
import Testing

@Suite struct Grouping {
    @Test func groupSum() throws {
        let sales = try sales()
        // tag::group-sum[]
        let unitsByRegion = try sales.grouped(by: "region").agg("sum(units)")
        // region  | units
        // East    | 15
        // West    | 22
        // Central | 8
        // North   | 10
        // end::group-sum[]
        #expect(try unitsByRegion.strings("region") == ["East", "West", "Central", "North"])
        #expect(try unitsByRegion.column("units", as: Int.self) == [15, 22, 8, 10])
    }

    @Test func groupAggregate() throws {
        let sales = try sales()
        // tag::group-aggregate[]
        let summary = try sales.grouped(by: "product").agg(
            "sum(units)",
            "mean(price) as average price",
            "count() as orders",
            "n_unique(city) as cities",
            "median(units) as median units"
        )
        // end::group-aggregate[]
        #expect(summary.columns == ["product", "units", "average price", "orders", "cities", "median units"])
        #expect(try summary.strings("product") == ["Laptop", "Phone", "Tablet"])
        #expect(try summary.column("orders", as: Int.self) == [4, 5, 3])
        #expect(try summary.doubles("median units") == [2, 7, 5])
    }

    @Test func groupKeys() throws {
        let sales = try sales()
        // tag::group-keys[]
        let byRegionAndProduct = try sales.grouped(by: "region", "product").agg("sum(units)")
        let orders = try sales.grouped(by: "city").count() // a column "count"
        let largestFirst = try orders.sorted(by: "count", descending: true)
        // end::group-keys[]
        #expect(byRegionAndProduct.columns == ["region", "product", "units"])
        #expect(byRegionAndProduct.height == 11)
        #expect(try largestFirst.column("count", as: Int.self) == [3, 2, 2, 2, 2, 1])
        #expect(try largestFirst.strings("city")[0] == "Zurich")
    }

    @Test func wholeFrame() throws {
        let sales = try sales()
        // tag::group-all[]
        // no key: one row, the aggregations of the whole frame
        let totals = try sales.grouped(by: []).agg("sum(units) as units", "mean(price) as average price")
        // end::group-all[]
        #expect(try totals.column("units", as: Int.self) == [55])
    }
}
