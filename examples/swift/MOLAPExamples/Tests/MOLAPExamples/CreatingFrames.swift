// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import MOLAP
import Testing

@Suite struct CreatingFrames {
    @Test func fromColumns() throws {
        // tag::from-columns[]
        let cities = try DataFrame([
            "city": ["Zurich", "Geneva", "Basel"],
            "population": [443_037, 209_061, 177_571],
            "area": [87.88, 15.93, 23.91],
        ])
        // end::from-columns[]
        #expect(cities.columns == ["city", "population", "area"])
        #expect(cities.dtypes == [.str, .i64, .f64])
        #expect(try cities.column("population", as: Int.self)[1] == 209_061)
    }

    @Test func builder() throws {
        // tag::builder[]
        let cities = try DataFrame(columns: [
            Column("city", ["Zurich", "Geneva", "Basel"]),
            Column("population", [Int32(443_037), 209_061, 177_571]),
            Column("area", [87.88, 15.93, nil]), // a missing value
        ])
        // end::builder[]
        #expect(cities.height == 3)
        #expect(try cities.dtype("population") == .i32)
        #expect(try cities.doubles("area")[2] == nil)
    }

    @Test func fromObjects() throws {
        // tag::from-objects[]
        struct City {
            let name: String
            let population: Int
            let area: Double
        }
        let list = [City(name: "Zurich", population: 443_037, area: 87.88), City(name: "Geneva", population: 209_061, area: 15.93)]

        // a column per property, mapped from the structs
        let cities = try DataFrame([
            "city": list.map(\.name),
            "density": list.map { Double($0.population) / $0.area },
        ])
        // end::from-objects[]
        #expect(try cities.strings("city")[1] == "Geneva")
        #expect(try cities.doubles("density")[0] == 443_037 / 87.88)
    }

    @Test func fromCSV() throws {
        // tag::from-csv[]
        let sales = try DataFrame(csvFile: salesCSV)
        print(sales.columns) // ["date", "region", "city", "product", "units", "price"]
        print(sales.height) // 12
        // end::from-csv[]
        #expect(sales.height == 12)
        #expect(sales.columns == ["date", "region", "city", "product", "units", "price"])
    }
}
