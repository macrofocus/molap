// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import MOLAP
import Testing

@Suite struct Expressions {
    @Test func expressionColumns() throws {
        let sales = try sales()
        // tag::expression-columns[]
        let df = try sales
            .withColumn("revenue", "units * price")
            .withColumn("size", "IF units >= 5 THEN 'large' ELSE 'small'")
            .withColumn("label", "UPPER(LEFT(city, 3)) + '-' + product")
        print(try df.doubles("revenue")[0]!) // 3600.0
        print(try df.strings("size")[1]!) // large
        print(try df.strings("label")[0]!) // ZUR-Laptop
        // end::expression-columns[]
        #expect(try df.doubles("revenue")[0] == 3600)
        #expect(try df.strings("size")[1] == "large")
        #expect(try df.strings("label")[0] == "ZUR-Laptop")
        #expect(try df.dtype("revenue") == .f64)
        #expect(try df.dtype("size") == .str)
    }

    @Test func operators() throws {
        let sales = try sales()
        // tag::operators[]
        let df = try sales
            .withColumn("discounted", "ROUND(price * 0.9)")
            .withColumn("eastern big", "region = 'East' AND units > 4")
            .withColumn("power", "2 ^ 10 + (7 % 4)")
            .withColumn("row", "ROW() + 1") // the position of the row, from 0
        // end::operators[]
        #expect(try df.doubles("discounted")[0] == 1080)
        #expect(try Array(df.column("eastern big", as: Bool.self).prefix(6)) == [false, false, true, false, false, true])
        #expect(try df.doubles("power")[0] == 1027)
        #expect(try df.column("row", as: Int.self)[11] == 12)
    }

    @Test func fieldNames() throws {
        let sales = try sales()
        // tag::field-names[]
        let df = try sales
            .renaming("price", to: "unit price")
            // a name with spaces, or one that clashes with a keyword, in brackets
            .withColumn("revenue", "units * [unit price]")
            // a computed column can use another
            .withColumn("big", "revenue > 5000")
        let big = try df.filter("big")
        // end::field-names[]
        #expect(try big.strings("city") == ["Geneva", "Basel"])
    }

    @Test func parseErrors() throws {
        let sales = try sales()
        // tag::parse-errors[]
        do {
            _ = try sales.filter("units * * price")
        } catch let error as MOLAPError {
            print(error.message) // Unexpected '*' (at position 8 in "units * * price")
        }
        // end::parse-errors[]
        let error = #expect(throws: MOLAPError.self) { try sales.filter("units * * price") }
        #expect(error?.message.contains("position 8") == true)
    }
}
