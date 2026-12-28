// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import Foundation
import MOLAP
import Testing

@Suite struct Dates {
    @Test func dates() throws {
        // tag::dates[]
        // the CSV reader keeps ISO dates as text: TO_DATE makes them dates
        let sales = try MOLAPExamples.sales().withColumn("date", "TO_DATE(date)")
        let days = try sales.dates("date") // [CalendarDate?]
        print(days[0]!) // 2026-01-05
        let february = try sales.filter("date >= TO_DATE('2026-02-01')") // 4 rows

        // a column of CalendarDates is of type date, one of Dates of type datetime (in UTC, to the microsecond)
        let utc = ISO8601DateFormatter()
        let visits = try DataFrame([
            "day": (1...3).map { CalendarDate(year: 2026, month: 3, day: $0) },
            "opened": ["2026-03-01T08:30:00Z", "2026-03-02T12:00:00Z", "2026-03-03T17:45:00Z"].map { utc.date(from: $0) },
        ])
        print(visits.dtypes) // [date, datetime]
        let opened = try visits.dateTimes("opened") // [Date?]
        // end::dates[]
        #expect(try sales.dtype("date") == .date)
        #expect(days[0] == CalendarDate(year: 2026, month: 1, day: 5))
        #expect(february.height == 4)
        #expect(visits.dtypes == [.date, .datetime])
        #expect(try visits.dates("day") == [CalendarDate("2026-03-01"), CalendarDate("2026-03-02"), CalendarDate("2026-03-03")])
        #expect(opened == [utc.date(from: "2026-03-01T08:30:00Z"), utc.date(from: "2026-03-02T12:00:00Z"),
                           utc.date(from: "2026-03-03T17:45:00Z")])
        #expect(try visits.strings("day")[0] == "2026-03-01")
    }
}
