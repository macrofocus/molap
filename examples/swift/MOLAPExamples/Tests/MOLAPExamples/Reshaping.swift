// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import MOLAP
import Testing

@Suite struct Reshaping {
    @Test func pivot() throws {
        let sales = try sales()
        // tag::pivot[]
        // a row per region, a column per product, the units sold
        let wide = try sales.pivot(index: ["region"], columns: "product", values: "units", aggregate: .sum)
        // region  | Laptop | Phone | Tablet
        // East    | 3.0    | 7.0   | 5.0
        // West    | 2.0    | 14.0  | 6.0
        // Central | 1.0    | 3.0   | 4.0
        // North   | 2.0    | 8.0   | null
        let counts = try sales.pivot(index: ["region"], columns: "product", values: "units", aggregate: .count)
        // end::pivot[]
        #expect(wide.columns == ["region", "Laptop", "Phone", "Tablet"])
        #expect(try wide.doubles("Phone") == [7, 14, 3, 8])
        #expect(try wide.doubles("Tablet")[3] == nil)
        #expect(try counts.column("Laptop", as: Int.self) == [1, 1, 1, 1])
    }

    @Test func gather() throws {
        // tag::gather[]
        let wide = try DataFrame(["city": ["Zurich", "Bern"], "2025": [10, 4], "2026": [12, 6]])
        let long = try wide.melt(ids: ["city"], values: ["2025", "2026"], variableName: "year", valueName: "units")
        // city   | year | units
        // Zurich | 2025 | 10
        // Bern   | 2025 | 4
        // Zurich | 2026 | 12
        // Bern   | 2026 | 6
        // end::gather[]
        #expect(long.columns == ["city", "year", "units"])
        let rows = try zip(zip(long.strings("city"), long.strings("year")), long.column("units", as: Int.self))
            .map { "\($0.0.0!) \($0.0.1!) \($0.1!)" }.sorted()
        #expect(rows == ["Bern 2025 4", "Bern 2026 6", "Zurich 2025 10", "Zurich 2026 12"])
    }

    @Test func concat() throws {
        // tag::concat[]
        let january = try DataFrame(["city": ["Zurich"], "units": [15]])
        let february = try DataFrame(["city": ["Basel"], "units": [10]])
        let both = try DataFrame.concat([january, february]) // the rows of one after the other
        // end::concat[]
        #expect(try both.strings("city") == ["Zurich", "Basel"])
    }
}
