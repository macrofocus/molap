// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import MOLAP
import Testing

@Suite struct MissingValues {
    let readings: DataFrame

    init() throws {
        // tag::data[]
        let readings = try DataFrame([
            "station": ["Zurich", "Bern", "Basel", "Geneva"],
            "temperature": [3.5, nil, .nan, 6.0],
            "rain": [1.2, 0.0, nil, 2.4],
        ])
        // end::data[]
        self.readings = readings
    }

    @Test func drop() throws {
        // tag::drop[]
        let withTemperature = try readings.droppingNulls("temperature") // Basel's NaN kept
        let complete = try readings.droppingNulls() // a null in any column: dropped
        // end::drop[]
        #expect(withTemperature.height == 3)
        #expect(try complete.strings("station") == ["Zurich", "Geneva"])
    }

    @Test func fill() throws {
        // tag::fill[]
        let zeros = try readings.fillingNulls("rain", with: 0)

        // the average of the known temperatures, computed in Swift (nil and NaN left out)
        let known = try readings.doubles("temperature").compactMap { $0 }.filter { !$0.isNaN }
        let average = known.reduce(0, +) / Double(known.count) // 4.75
        let filled = try readings.fillingNulls("temperature", with: average)
        // end::fill[]
        #expect(try zeros.doubles("rain")[2] == 0)
        let t = try filled.doubles("temperature")
        #expect(t[0] == 3.5 && t[1] == 4.75 && t[3] == 6)
        #expect(t[2]!.isNaN)
    }

    @Test func statistics() throws {
        // tag::statistics-skip[]
        // statistics leave the nulls out; NaN is a number, which makes them NaN
        let stats = try readings.grouped(by: []).agg("sum(rain) as rain", "mean(temperature) as temperature")
        print(try stats.doubles("rain")) // [Optional(3.6)]
        print(try stats.doubles("temperature")) // [Optional(nan)]
        // end::statistics-skip[]
        #expect(abs(try stats.doubles("rain")[0]! - 3.6) < 1e-9)
        #expect(try stats.doubles("temperature")[0]!.isNaN)
    }
}
