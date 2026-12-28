// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import MOLAP
import Testing

@Suite struct ComputedColumns {
    @Test func computed() throws {
        let sales = try sales()
        // tag::add-computed[]
        // computed a whole column at a time by MOLAP, from its expression
        let df = try sales.withColumn("revenue", "units * price")
        let total = try df.doubles("revenue").compactMap { $0 }.reduce(0, +)
        print(total) // 37600.0
        // end::add-computed[]
        #expect(total == 37_600)
    }

    @Test func several() throws {
        let sales = try sales()
        // tag::add-several[]
        let df = try sales.withColumn("revenue", "units * price").withColumn("label", "product + ' in ' + city")
        // end::add-several[]
        #expect(try df.strings("label")[0] == "Laptop in Zurich")
    }

    @Test func insertReplace() throws {
        let sales = try sales()
        // tag::insert-replace[]
        // a column of the same name is replaced, in its place
        let doubled = try sales.withColumn("units", "units * 2")
        let cents = try sales.withColumn("cents", "ROUND(price * 100)").dropping("price")
        // computed in Swift, then made a column
        let numbered = try DataFrame(["id": Array(1...sales.height)])
        // end::insert-replace[]
        #expect(doubled.columns == sales.columns)
        #expect(try doubled.column("units", as: Int.self)[0] == 6)
        #expect(try cents.doubles("cents")[0] == 120_000)
        #expect(numbered.height == 12)
    }
}
