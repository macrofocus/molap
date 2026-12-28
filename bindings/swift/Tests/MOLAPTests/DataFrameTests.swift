// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// The binding against the C library: every wrapper called, its result checked.
import Foundation
import MOLAP
import Testing

let salesText = "city,product,price,quantity\nZurich,apple,1.5,10\nZurich,pear,2.0,4\nBern,apple,1.2,7\nGeneva,pear,2.5,\nBern,pear,2.1,3\n"

func sales() throws -> DataFrame { try DataFrame(csv: salesText) }

@Test func version() {
    #expect(molapVersion.hasPrefix("20"))
}

@Test func shapeNamesTypes() throws {
    let df = try sales()
    #expect(df.shape == (5, 4))
    #expect(df.columns == ["city", "product", "price", "quantity"])
    #expect(try df.dtype("price") == .f64)
    #expect(df.dtypes[0] == .str)
    #expect(df.dtypes[3].isNumeric)
    #expect(throws: MOLAPError.self) { try df.dtype("nope") }
}

@Test func valuesWithNulls() throws {
    let df = try sales()
    #expect(try df.strings("city")[3] == "Geneva")
    #expect(try df.doubles("quantity")[3] == nil)
    #expect(try df.column("quantity", as: Int32.self)[0] == 10)
    #expect(try df.column("quantity", as: Int.self)[4] == 3)
    #expect(try df.column("quantity", as: Int64.self)[1] == 4)
}

@Test func errorsCarryTheMessage() throws {
    let error = #expect(throws: MOLAPError.self) { try sales().filter("cost > 3") }
    #expect(error?.message.contains("cost") == true)
    #expect(throws: MOLAPError.self) { try DataFrame(csvFile: "/no/such/file.csv") }
}

@Test func building() throws {
    let df = try DataFrame([
        "x": [1.5, 2.5, 3.5],
        "maybe": [1.0, nil, 3.0],
        "n": [1, 2, 3],
        "n32": [Int32(1), 2, 3],
        "flag": [true, false, true],
        "name": ["a", nil, "c"],
    ])
    #expect(df.shape == (3, 6))
    #expect(try df.doubles("maybe") == [1.0, nil, 3.0])
    #expect(try df.column("flag", as: Bool.self) == [true, false, true])
    #expect(try df.strings("name") == ["a", nil, "c"])
    #expect(try df.dtype("n") == .i64)
    #expect(try df.dtype("n32") == .i32)
    #expect(throws: MOLAPError.self) { try DataFrame(["a": [1, 2], "b": [1]]) }
    let empty = try DataFrame(columns: [Column("a", [Double]()), Column("s", [String]())])
    #expect(empty.shape == (0, 2))
}

@Test func rows() throws {
    let df = try sales()
    #expect(try df.head(2).height == 2)
    #expect(try df.tail(1).strings("city") == ["Bern"])
    #expect(try df.slice(offset: 1, length: 2).strings("product") == ["pear", "apple"])
    let sorted = try df.sorted(by: ["city", "price"], descending: [false, true])
    #expect(try sorted.doubles("price")[0] == 2.1)
    #expect(throws: MOLAPError.self) { try df.sorted(by: ["city"], descending: [true, false]) }
    #expect(try df.sorted(by: "price", descending: true).doubles("price")[0] == 2.5)
    #expect(try df.unique("city").height == 3)
    #expect(try df.unique().height == 5)
    #expect(try df.droppingNulls().height == 4)
    #expect(try df.fillingNulls("quantity", with: 0).doubles("quantity")[3] == 0)
    #expect(try df.fillingNulls("city", with: "?").height == 5)
}

@Test func columns() throws {
    let df = try sales()
    #expect(try df.selecting("price", "city").columns == ["price", "city"])
    #expect(try df.dropping("price").width == 3)
    #expect(try df.renaming("city", to: "town").columns[0] == "town")
    #expect(try df.withColumn("revenue", "price * quantity").doubles("revenue")[0] == 15)
    let replaced = try df.withColumn("price", "price * 2")
    #expect(replaced.columns == df.columns)
}

@Test func groupsAndJoins() throws {
    let df = try sales()
    let g = try df.grouped(by: "city").agg("sum(quantity) as units", "mean(price)", "count()").sorted(by: "city")
    #expect(g.columns == ["city", "units", "price", "count"])
    #expect(try g.doubles("units") == [10, 0, 14])
    #expect(try df.grouped(by: "product").count().height == 2)

    let cantons = try DataFrame(["city": ["Zurich", "Bern"], "canton": ["ZH", "BE"]])
    #expect(try df.joined(cantons, on: "city").height == 4)
    #expect(try df.joined(cantons, on: "city", kind: .left).height == 5)
    #expect(try df.joined(cantons, on: "city", kind: .anti).height == 1)
    let towns = try cantons.renaming("city", to: "town")
    #expect(try df.joined(towns, on: ["city"], rightOn: ["town"]).height == 4)
    let first = try df.selecting("city", "price").unique("city")
    let suffixed = try df.joined(first, on: "city", suffix: "_first")
    #expect(suffixed.columns.contains("price_first"))
    #expect(try DataFrame.concat([df, df, df]).height == 15)
    #expect(try df.appending(df).height == 10)
}

@Test func reshapingAndStatistics() throws {
    let df = try sales()
    #expect(try df.pivot(index: ["city"], columns: "product", values: "quantity").columns == ["city", "apple", "pear"])
    #expect(try df.selecting("city", "price", "quantity").melt(ids: ["city"]).shape == (10, 3))
    let named = try df.melt(ids: ["city"], values: ["price"], variableName: "what", valueName: "amount")
    #expect(named.columns == ["city", "what", "amount"])
    #expect(try df.valueCounts("city").column("count", as: Int.self)[0] == 2)
    let summary = try df.describe()
    #expect(summary.height == 4)
    #expect(try summary.doubles("mean")[2] == 1.86)
    #expect(try df.filter("price > 2").collect().height == 2)
}

@Test func outputRoundTrips() throws {
    let df = try sales()
    #expect(try DataFrame(csv: df.csv()).shape == (5, 4))
    #expect(try DataFrame(json: df.json()).height == 5)
    #expect(try DataFrame(parquet: df.parquet()).shape == (5, 4))
    let dir = FileManager.default.temporaryDirectory.appendingPathComponent("molap-swift-\(getpid())")
    try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    defer { try? FileManager.default.removeItem(at: dir) }
    try df.writeCSV(to: dir.appendingPathComponent("s.csv"))
    try df.writeParquet(to: dir.appendingPathComponent("s.parquet"))
    #expect(try DataFrame(contentsOfCSVFile: dir.appendingPathComponent("s.csv")).height == 5)
    #expect(try DataFrame(parquetFile: dir.appendingPathComponent("s.parquet").path).height == 5)
    #expect(df.description.contains("Geneva"))
    #expect(df.debugDescription.hasPrefix("DataFrame: 5 rows × 4 columns"))
}

@Test func derivedFramesOutliveTheirSource() throws {
    var df: DataFrame? = try sales()
    let filtered = try df!.filter("price > 2")
    df = nil
    #expect(try filtered.strings("city") == ["Geneva", "Bern"])
}

@Test func framesAreSharedBetweenTasks() async throws {
    let df = try sales().withColumn("revenue", "price * quantity")
    try await withThrowingTaskGroup(of: Void.self) { group in
        for i in 0..<8 {
            group.addTask { () throws -> Void in
                for _ in 0..<50 {
                    #expect(try df.grouped(by: "city").agg("sum(revenue)").height == 3)
                    let error = #expect(throws: MOLAPError.self) { try df.filter("nothing\(i) > 1") }
                    #expect(error?.message.contains("nothing\(i)") == true)
                }
            }
        }
        try await group.waitForAll()
    }
}

@Test func fillingNullsOfEveryType() throws {
    let df = try DataFrame([
        "n": [Int32(1), nil],
        "x": [1.5, nil],
        "flag": [true, nil],
        "name": ["a", nil],
    ])
    #expect(try df.fillingNulls("n", with: 2).column("n", as: Int32.self) == [1, 2])
    #expect(try df.dtype("n") == .i32)
    #expect(try df.fillingNulls("n", with: 2.0).column("n", as: Int32.self) == [1, 2])
    #expect(try df.fillingNulls("n", with: 2.0).dtype("n") == .i32)
    let error = #expect(throws: MOLAPError.self) { try df.fillingNulls("n", with: 2.5) }
    #expect(error?.message.contains("not a whole number") == true)
    #expect(try df.fillingNulls("x", with: 7).doubles("x") == [1.5, 7.0])
    #expect(try df.fillingNulls("x", with: 0.25).doubles("x") == [1.5, 0.25])
    #expect(try df.fillingNulls("flag", with: false).column("flag", as: Bool.self) == [true, false])
    #expect(try df.fillingNulls("name", with: "?").strings("name") == ["a", "?"])
    #expect(throws: MOLAPError.self) { try df.fillingNulls("nope", with: 1) }
}

@Test func calendarDates() {
    let d = CalendarDate(year: 2026, month: 3, day: 1)
    #expect(d.daysSinceEpoch == 20513)
    #expect(d.components == (2026, 3, 1))
    #expect(d.description == "2026-03-01")
    #expect(CalendarDate("2026-03-01") == d)
    #expect(CalendarDate("2026-02-29") == nil)
    #expect(CalendarDate("2024-02-29")?.adding(days: 1) == CalendarDate(year: 2024, month: 3, day: 1))
    #expect(CalendarDate(daysSinceEpoch: 0).description == "1970-01-01")
    #expect(CalendarDate(daysSinceEpoch: -1).description == "1969-12-31")
    #expect(CalendarDate(year: 1600, month: 2, day: 29).components == (1600, 2, 29))
    #expect(CalendarDate(d.date) == d)
    #expect(CalendarDate(Date(timeIntervalSince1970: -1)) == CalendarDate(daysSinceEpoch: -1))
    #expect(d < d.adding(days: 1))
    // every day of four centuries back and forth
    for n in Int32(-146_097)...Int32(146_097) {
        let c = CalendarDate(daysSinceEpoch: n).components
        #expect(CalendarDate(year: c.year, month: c.month, day: c.day).daysSinceEpoch == n)
    }
}

@Test func datesInAndOut() throws {
    let days = [CalendarDate(year: 2026, month: 3, day: 1), nil, CalendarDate(year: 1969, month: 12, day: 31)]
    let utc = ISO8601DateFormatter()
    let times = [utc.date(from: "2026-03-01T08:30:00Z")!, Date(timeIntervalSince1970: -0.000001), nil]
    let df = try DataFrame(["day": days, "at": times])
    #expect(df.dtypes == [.date, .datetime])
    #expect(try df.dates("day") == days)
    #expect(try df.dateTimes("at") == times)
    #expect(try df.strings("day") == ["2026-03-01", nil, "1969-12-31"])
    // a date read as a date-time: midnight UTC
    #expect(try df.dateTimes("day")[0] == utc.date(from: "2026-03-01T00:00:00Z"))
    // microseconds kept
    let precise = Date(timeIntervalSince1970: 1_772_353_800.123456)
    #expect(try DataFrame(["t": [precise]]).column("t", as: Date.self)[0]!.timeIntervalSince1970 == 1_772_353_800.123456)
    // text to dates, expressions on dates
    let text = try DataFrame(csv: "when,n\n2026-01-05,1\n2026-02-09,2\n,3\n").withColumn("when", "TO_DATE(when)")
    #expect(try text.dtype("when") == .date)
    #expect(try text.dates("when") == [CalendarDate("2026-01-05"), CalendarDate("2026-02-09"), nil])
    #expect(try text.filter("when >= TO_DATE('2026-02-01')").height == 1)
    #expect(try text.withColumn("month", "MONTH(when)").column("month", as: Int32.self) == [1, 2, nil])
    #expect(throws: MOLAPError.self) { try text.dates("n") }
    // through Parquet
    #expect(try DataFrame(parquet: df.parquet()).dates("day") == days)
}

@Test func buildingRefusesTwoColumnsOfOneName() throws {
    let error = #expect(throws: MOLAPError.self) { try DataFrame(["a": [1, 2], "b": [3, 4], "a": [5, 6]]) }
    #expect(error?.message == "two columns named 'a'")
}

@Test func sqlOverOneFrame() throws {
    let result = try sales().sql(
        "SELECT city, SUM(price * quantity) AS revenue, COUNT(*) AS n FROM self GROUP BY city ORDER BY revenue DESC"
    )
    #expect(result.columns == ["city", "revenue", "n"])
    #expect(try result.strings("city") == ["Zurich", "Bern", "Geneva"])
    let revenue = try result.doubles("revenue")
    #expect(revenue[0] == 23 && abs(revenue[1]! - 14.7) < 1e-9 && revenue[2] == nil)
    #expect(try result.column("n", as: Int.self) == [2, 2, 1])
    let error = #expect(throws: MOLAPError.self) { try sales().sql("SELECT nope FROM self") }
    #expect(error?.message.contains("nope") == true)
    #expect(throws: MOLAPError.self) { try sales().sql("SELECT city, ROW_NUMBER() OVER () FROM self") }
}

@Test func sqlContext() throws {
    var cities: DataFrame? = try DataFrame(csv: "name,country\nZurich,CH\nBern,CH\nParis,FR\n")
    let context = try SQLContext()
    #expect(context.tables == [])
    try context.register(sales(), as: "sales").register(cities!, as: "cities")
    cities = nil // the context keeps it
    #expect(context.tables == ["sales", "cities"])
    let joined = try context.execute(
        "SELECT c.country, SUM(s.quantity) AS units FROM sales s LEFT JOIN cities c ON s.city = c.name GROUP BY c.country ORDER BY 1"
    )
    #expect(try joined.strings("country") == ["CH", nil])
    #expect(try joined.column("units", as: Int.self)[0] == 24)
    let error = #expect(throws: MOLAPError.self) { try context.execute("SELECT nope FROM sales") }
    #expect(error?.message.contains("Unknown column 'nope'") == true)
    #expect(try context.unregister("cities"))
    #expect(try !context.unregister("cities"))
    #expect(throws: MOLAPError.self) { try context.execute("SELECT * FROM cities") }
    #expect(context.tables == ["sales"])

    let literal = try SQLContext(["a": sales(), "b": sales().head(1)])
    #expect(try literal.execute("SELECT * FROM a UNION ALL SELECT * FROM b").height == 6)
}

@Test func manyContextsAreReleased() throws {
    let df = try sales()
    for _ in 0..<2000 {
        let context = try SQLContext(["t": df])
        #expect(try context.execute("SELECT COUNT(*) AS n FROM t").height == 1)
    }
}
