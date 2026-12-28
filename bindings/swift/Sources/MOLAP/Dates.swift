// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// Dates and date-times of MOLAP's columns: a "date" column holds days (CalendarDate), a "datetime" column instants of
// no time zone, read and written as Foundation Dates in UTC.
import CMOLAP
import Foundation

/// A day of the proleptic Gregorian calendar, without a time or a time zone: a value of a column of type `date`.
///
/// `CalendarDate(year: 2026, month: 3, day: 1)`, `CalendarDate("2026-03-01")`; held as the number of days since
/// 1970-01-01, as MOLAP holds it.
public struct CalendarDate: Hashable, Comparable, Sendable, LosslessStringConvertible {
    /// The number of days since 1970-01-01 (negative before).
    public let daysSinceEpoch: Int32

    public init(daysSinceEpoch: Int32) {
        self.daysSinceEpoch = daysSinceEpoch
    }

    /// The day `day` of the month `month` (1 to 12) of the year `year`; the month and the day must exist.
    public init(year: Int, month: Int, day: Int) {
        precondition((1...12).contains(month), "no month \(month)")
        precondition((1...CalendarDate.days(inMonth: month, of: year)).contains(day), "no day \(day) in \(year)-\(month)")
        daysSinceEpoch = Int32(CalendarDate.days(year: year, month: month, day: day))
    }

    /// The day written as `yyyy-MM-dd`, nil if the text is not one.
    public init?(_ description: String) {
        let parts = description.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3, parts[1].count == 2, parts[2].count == 2,
              let y = Int(parts[0]), let m = Int(parts[1]), let d = Int(parts[2]),
              (1...12).contains(m), (1...CalendarDate.days(inMonth: m, of: y)).contains(d)
        else { return nil }
        self.init(year: y, month: m, day: d)
    }

    /// The day in UTC of the instant `date`.
    public init(_ date: Date) {
        daysSinceEpoch = Int32((date.timeIntervalSince1970 / 86_400).rounded(.down))
    }

    /// (year, month, day)
    public var components: (year: Int, month: Int, day: Int) {
        // the inverse of days(year:month:day:), after Howard Hinnant's civil_from_days
        let z = Int(daysSinceEpoch) + 719_468
        let era = (z >= 0 ? z : z - 146_096) / 146_097
        let doe = z - era * 146_097
        let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365
        let doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        let mp = (5 * doy + 2) / 153
        let day = doy - (153 * mp + 2) / 5 + 1
        let month = mp < 10 ? mp + 3 : mp - 9
        return (yoe + era * 400 + (month <= 2 ? 1 : 0), month, day)
    }

    public var year: Int { components.year }
    public var month: Int { components.month }
    public var day: Int { components.day }

    /// Midnight in UTC at the start of the day.
    public var date: Date { Date(timeIntervalSince1970: Double(daysSinceEpoch) * 86_400) }

    /// The day `days` days later (earlier if negative).
    public func adding(days: Int) -> CalendarDate { CalendarDate(daysSinceEpoch: daysSinceEpoch + Int32(days)) }

    /// `yyyy-MM-dd`
    public var description: String {
        let (y, m, d) = components
        let year = y < 0 ? "-" + String(format: "%04d", -y) : String(format: "%04d", y)
        return year + String(format: "-%02d-%02d", m, d)
    }

    public static func < (a: CalendarDate, b: CalendarDate) -> Bool { a.daysSinceEpoch < b.daysSinceEpoch }

    /// Days since 1970-01-01, after Howard Hinnant's days_from_civil.
    static func days(year: Int, month: Int, day: Int) -> Int {
        let y = month <= 2 ? year - 1 : year
        let era = (y >= 0 ? y : y - 399) / 400
        let yoe = y - era * 400
        let doy = (153 * (month + (month > 2 ? -3 : 9)) + 2) / 5 + day - 1
        let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }

    static func days(inMonth month: Int, of year: Int) -> Int {
        switch month {
        case 2: (year % 4 == 0 && year % 100 != 0) || year % 400 == 0 ? 29 : 28
        case 4, 6, 9, 11: 30
        default: 31
        }
    }
}

/// A column of type `date`: `try DataFrame(["day": [CalendarDate(year: 2026, month: 3, day: 1)]])`.
extension CalendarDate: ColumnElement, ColumnValue {
    public var columnElement: CalendarDate? { self }
    public static func add(_ values: [CalendarDate?], name: String, to builder: OpaquePointer) -> Int32 {
        Int32.addValues(values.map { $0?.daysSinceEpoch }, name: name, to: builder) { molap_builder_add_date($0, $1, $2, $3) }
    }
    public static func read(_ frame: DataFrame, _ name: String) throws -> [CalendarDate?] {
        try Int32.readValues(frame, name) { molap_column_date($0, $1, $2, $3) }.map { $0.map(CalendarDate.init(daysSinceEpoch:)) }
    }
}

/// A column of type `datetime` (no time zone), its values the `Date`s in UTC, to the microsecond. Read, a column of
/// type `date` gives midnight in UTC, one of type `instant` its instants.
extension Date: ColumnElement, ColumnValue {
    public var columnElement: Date? { self }
    public static func add(_ values: [Date?], name: String, to builder: OpaquePointer) -> Int32 {
        Int64.addValues(values.map { $0.map(\.microsecondsSinceEpoch) }, name: name, to: builder) {
            molap_builder_add_datetime($0, $1, $2, $3)
        }
    }
    public static func read(_ frame: DataFrame, _ name: String) throws -> [Date?] {
        try Int64.readValues(frame, name) { molap_column_datetime($0, $1, $2, $3) }.map { $0.map(Date.init(microsecondsSinceEpoch:)) }
    }

    /// The date of a number of microseconds since 1970-01-01T00:00 UTC.
    init(microsecondsSinceEpoch micros: Int64) {
        let seconds = micros >= 0 ? micros / 1_000_000 : (micros - 999_999) / 1_000_000
        self.init(timeIntervalSince1970: Double(seconds) + Double(micros - seconds * 1_000_000) / 1_000_000)
    }

    /// The number of microseconds since 1970-01-01T00:00 UTC, rounded.
    var microsecondsSinceEpoch: Int64 { Int64((timeIntervalSince1970 * 1_000_000).rounded()) }
}

extension DataFrame {
    /// The values of the column `name` (of type `date`) as days, `nil` where null.
    public func dates(_ name: String) throws -> [CalendarDate?] { try column(name, as: CalendarDate.self) }

    /// The values of the column `name` (of type `datetime`, `instant` or `date`) as `Date`s in UTC, `nil` where null.
    public func dateTimes(_ name: String) throws -> [Date?] { try column(name, as: Date.self) }
}
