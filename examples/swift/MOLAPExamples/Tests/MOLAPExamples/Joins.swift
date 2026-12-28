// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import MOLAP
import Testing

@Suite struct Joins {
    let sales: DataFrame
    let cantons: DataFrame

    init() throws {
        sales = try MOLAPExamples.sales()
        // tag::cantons[]
        let cantons = try DataFrame([
            "city": ["Zurich", "Geneva", "Bern", "Lausanne", "Basel", "Winterthur"],
            "canton": ["ZH", "GE", "BE", "VD", "BS", "ZH"],
        ])
        // end::cantons[]
        self.cantons = cantons
    }

    @Test func innerLeft() throws {
        // tag::inner-left[]
        let inner = try sales.joined(cantons, on: "city") // Lucerne is not in the cantons: its sale left out
        let left = try sales.joined(cantons, on: "city", kind: .left) // every sale, the canton of Lucerne nil
        let full = try sales.joined(cantons, on: "city", kind: .full) // and Winterthur, without sales
        // end::inner-left[]
        #expect(inner.height == 11)
        #expect(left.height == 12)
        #expect(full.height == 13)
        #expect(try left.strings("canton")[9] == nil)
    }

    @Test func semiAnti() throws {
        // tag::semi-anti[]
        let inCantons = try sales.joined(cantons, on: "city", kind: .semi) // the sales of a city in the cantons
        let elsewhere = try sales.joined(cantons, on: "city", kind: .anti) // the others
        // end::semi-anti[]
        #expect(inCantons.height == 11)
        #expect(inCantons.columns == sales.columns)
        #expect(try elsewhere.strings("city") == ["Lucerne"])
    }

    @Test func collisions() throws {
        // tag::collisions[]
        let targets = try DataFrame(["city": ["Zurich", "Geneva"], "units": [20, 15]])
        // a column in both frames (other than the key) gets a suffix: "_right" unless given
        let vsTarget = try sales.joined(targets, on: "city", suffix: "_target")
        // end::collisions[]
        #expect(vsTarget.columns == ["date", "region", "city", "product", "units", "price", "units_target"])
    }

    @Test func differentNames() throws {
        // tag::join-on[]
        let towns = try DataFrame(["town": ["Zurich", "Basel"], "lake": [true, false]])
        let byLake = try sales.joined(towns, on: ["city"], rightOn: ["town"])
        // end::join-on[]
        #expect(byLake.height == 5)
        #expect(try byLake.column("lake", as: Bool.self)[0] == true)
    }
}
