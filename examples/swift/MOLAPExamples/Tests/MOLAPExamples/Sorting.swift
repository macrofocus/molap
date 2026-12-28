// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import MOLAP
import Testing

@Suite struct Sorting {
    @Test func sortBy() throws {
        let sales = try sales()
        // tag::sort-by[]
        let byCity = try sales.sorted(by: "city")
        let byCityThenUnits = try sales.sorted(by: ["city", "units"])
        let topSellers = try sales.sorted(by: "units", descending: true).head(3)
        // end::sort-by[]
        #expect(try byCity.strings("city")[0] == "Basel")
        #expect(try topSellers.column("units", as: Int.self) == [10, 8, 7])
        #expect(try Array(byCityThenUnits.column("units", as: Int.self).prefix(2)) == [2, 8])
    }

    @Test func directions() throws {
        let sales = try sales()
        // tag::sort-dsl[]
        // region ascending, then units descending
        let sorted = try sales.sorted(by: ["region", "units"], descending: [false, true])
        // end::sort-dsl[]
        #expect(try Array(sorted.strings("region").prefix(4)) == ["Central", "Central", "Central", "East"])
        #expect(try Array(sorted.column("units", as: Int.self).prefix(3)) == [4, 3, 1])
    }
}
