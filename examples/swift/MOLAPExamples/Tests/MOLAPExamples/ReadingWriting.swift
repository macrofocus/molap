// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import Foundation
import MOLAP
import Testing

@Suite struct ReadingWriting {
    @Test func csv() throws {
        // tag::csv[]
        let sales = try DataFrame(csvFile: salesCSV)
        let semicolons = try DataFrame(csv: "city;units\nZurich;3\nBern;4", delimiter: ";")

        let text = try sales.selecting("city", "units").head(2).csv()
        // city,units
        // Zurich,3
        // Geneva,10
        // end::csv[]
        #expect(semicolons.height == 2)
        #expect(text.replacingOccurrences(of: "\r\n", with: "\n") == "city,units\nZurich,3\nGeneva,10\n")
    }

    @Test func json() throws {
        let sales = try sales()
        // tag::json[]
        let json = try sales.selecting("city", "units").head(2).json()
        // [{"city":"Zurich","units":3},{"city":"Geneva","units":10}]

        let back = try DataFrame(json: json)
        // end::json[]
        #expect(json.filter { !$0.isWhitespace } == #"[{"city":"Zurich","units":3},{"city":"Geneva","units":10}]"#)
        #expect(try back.column("units", as: Int.self)[1] == 10)
    }

    @Test func parquet() throws {
        let sales = try sales()
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("molap-examples-\(getpid())")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let file = folder.appendingPathComponent("sales.parquet")
        // tag::parquet[]
        try sales.writeParquet(to: file)
        let again = try DataFrame(parquetFile: file.path)

        // or in memory, as Data
        let data: Data = try sales.parquet()
        let same = try DataFrame(parquet: data)
        // end::parquet[]
        #expect(again.height == 12)
        #expect(again.columns == sales.columns)
        #expect(try again.doubles("price")[0] == 1200)
        #expect(same.shape == (12, 6))
    }
}
