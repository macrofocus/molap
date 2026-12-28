// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import MOLAP
import Testing

@Suite struct Statistics {
    @Test func columnStatistics() throws {
        let sales = try sales()
        // tag::column-statistics[]
        let stats = try sales.grouped(by: []).agg(
            "sum(units) as sum",
            "mean(units) as mean", // 4.583…
            "median(units) as median", // 4.0
            "min(price) as min", // 480.0
            "max(price) as max", // 1200.0
            "std(units) as std" // the sample standard deviation
        )
        print(stats)
        // end::column-statistics[]
        #expect(try stats.column("sum", as: Int.self) == [55])
        #expect(try stats.doubles("median") == [4])
        #expect(try stats.doubles("min") == [480])
    }

    @Test func describe() throws {
        let sales = try sales()
        // tag::describe[]
        let summary = try sales.describe()
        // a row per column: name, type, count, unique, nulls, top, freq, mean, std, min, p25, median, p75, max
        // end::describe[]
        #expect(summary.columns == ["name", "type", "count", "unique", "nulls", "top", "freq", "mean", "std", "min", "p25", "median", "p75", "max"])
        #expect(summary.height == 6)
    }

    @Test func valueCounts() throws {
        let sales = try sales()
        // tag::value-counts[]
        let products = try sales.valueCounts("product")
        // product | count
        // Phone   | 5
        // Laptop  | 4
        // Tablet  | 3
        // end::value-counts[]
        #expect(products.columns == ["product", "count"])
        #expect(try products.strings("product") == ["Phone", "Laptop", "Tablet"])
        #expect(try products.column("count", as: Int.self) == [5, 4, 3])
    }
}
