// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// MOLAP in Swift: a binding over the C library of MOLAP (molap.h).
import CMOLAP
import Foundation

/// An error of MOLAP (the message of `molap_last_error`), or of the arguments before they reach it.
public struct MOLAPError: Error, CustomStringConvertible, Equatable, Sendable {
    public let message: String

    public init(_ message: String) {
        self.message = message
    }

    public var description: String { message }

    /// The last error of MOLAP on this thread.
    static func last() -> MOLAPError {
        guard let p = molap_last_error() else { return MOLAPError("unknown error of MOLAP") }
        return MOLAPError(String(cString: p))
    }
}

/// The type of a column, as MOLAP names it.
public enum DataType: Equatable, Hashable, Sendable, CustomStringConvertible {
    case f64, f32, i64, i32, i16, i8, bool, str, date, datetime, instant, time, geometry, object
    case other(String)

    init(name: String) {
        switch name {
        case "f64": self = .f64
        case "f32": self = .f32
        case "i64": self = .i64
        case "i32": self = .i32
        case "i16": self = .i16
        case "i8": self = .i8
        case "bool": self = .bool
        case "str": self = .str
        case "date": self = .date
        case "datetime": self = .datetime
        case "instant": self = .instant
        case "time": self = .time
        case "geometry": self = .geometry
        case "object": self = .object
        default: self = .other(name)
        }
    }

    public var description: String {
        switch self {
        case .f64: "f64"
        case .f32: "f32"
        case .i64: "i64"
        case .i32: "i32"
        case .i16: "i16"
        case .i8: "i8"
        case .bool: "bool"
        case .str: "str"
        case .date: "date"
        case .datetime: "datetime"
        case .instant: "instant"
        case .time: "time"
        case .geometry: "geometry"
        case .object: "object"
        case let .other(name): name
        }
    }

    /// Whether the values are numbers.
    public var isNumeric: Bool {
        switch self {
        case .f64, .f32, .i64, .i32, .i16, .i8: true
        default: false
        }
    }
}

/// How the rows of two frames are matched by ``DataFrame/joined(_:on:rightOn:kind:suffix:)``.
public enum JoinKind: String, Sendable {
    /// The pairs of rows that match.
    case inner
    /// Every row of the left frame, with the columns of its match or nulls.
    case left
    /// Every row of the right frame.
    case right
    /// Every row of both.
    case full
    /// The rows of the left frame that have a match (its columns only).
    case semi
    /// The rows of the left frame that have none.
    case anti
}

/// How the values of a ``DataFrame/pivot(index:columns:values:aggregate:)`` are aggregated.
public enum Aggregate: String, Sendable {
    case sum, mean, min, max, first, count
}

/// A MOLAP data frame: columns named by strings, rows by their position. Released when the last reference goes.
///
/// Frames are immutable: every operation returns a new frame (a view of this one where MOLAP has one), and the frame
/// it came from may be released first.
public final class DataFrame: CustomStringConvertible, CustomDebugStringConvertible, @unchecked Sendable {
    // @unchecked Sendable: the handle never changes and a frame is never modified; molap.h states that frames may be
    // used from several threads at once for reading, and its errors are per thread.
    let handle: OpaquePointer

    /// The frame of a handle returned by the library, or its last error if NULL.
    init(owning handle: OpaquePointer?) throws {
        guard let handle else { throw MOLAPError.last() }
        self.handle = handle
    }

    deinit {
        molap_free(handle)
    }

    // MARK: reading

    /// The frame of the CSV file at `path`: its first line the names of the columns, the types inferred.
    public convenience init(csvFile path: String, delimiter: Character = ",") throws {
        let d = try cDelimiter(delimiter)
        try self.init(owning: path.withCString { molap_read_csv_file($0, d) })
    }

    /// The frame of the CSV file at `url`.
    public convenience init(contentsOfCSVFile url: URL, delimiter: Character = ",") throws {
        try self.init(csvFile: url.path, delimiter: delimiter)
    }

    /// The frame of CSV text.
    public convenience init(csv text: String, delimiter: Character = ",") throws {
        let d = try cDelimiter(delimiter)
        try self.init(owning: text.withCString { molap_read_csv($0, d) })
    }

    /// The frame of a JSON array of objects (nested objects as `a.b` columns).
    public convenience init(json text: String) throws {
        try self.init(owning: text.withCString { molap_read_json($0) })
    }

    /// The frame of the Parquet file at `path`.
    public convenience init(parquetFile path: String) throws {
        try self.init(owning: path.withCString { molap_read_parquet_file($0) })
    }

    /// The frame of the bytes of a Parquet file.
    public convenience init(parquet data: Data) throws {
        let handle = data.withUnsafeBytes { raw in
            molap_read_parquet(raw.bindMemory(to: UInt8.self).baseAddress, Int64(raw.count))
        }
        try self.init(owning: handle)
    }

    // MARK: building

    /// The frame of the named columns, in order, all of the same length:
    /// `try DataFrame(["city": ["Zurich", "Bern"], "units": [3, 4]])`.
    public convenience init(_ columns: KeyValuePairs<String, any ColumnValues>) throws {
        try self.init(columns: columns.map { Column($0.key, $0.value) })
    }

    /// The frame of the `columns`, all of the same length.
    public convenience init(columns: [Column]) throws {
        try self.init(owning: build(columns))
    }

    // MARK: shape

    /// The number of rows.
    public var height: Int { Int(max(0, molap_height(handle))) }

    /// The number of columns.
    public var width: Int { Int(max(0, molap_width(handle))) }

    /// (rows, columns)
    public var shape: (rows: Int, columns: Int) { (height, width) }

    /// The names of the columns, in order.
    public var columns: [String] {
        (0..<Int32(width)).compactMap { takeString(molap_column_name(handle, $0)) }
    }

    /// The type of the column `name`.
    public func dtype(_ name: String) throws -> DataType {
        guard let t = takeString(name.withCString { molap_column_type(handle, $0) }) else { throw MOLAPError.last() }
        return DataType(name: t)
    }

    /// The types of the columns, in order.
    public var dtypes: [DataType] { columns.map { (try? dtype($0)) ?? .object } }

    // MARK: values

    /// The values of the column `name` converted to `type` (`Double`, `Int`, `Int32`, `Int64`, `Bool`, `String`,
    /// ``CalendarDate``, `Date`), `nil` where null.
    public func column<T: ColumnElement>(_ name: String, as type: T.Type = T.self) throws -> [T?] {
        try T.read(self, name)
    }

    /// The values of the column `name` as numbers, `nil` where null.
    public func doubles(_ name: String) throws -> [Double?] { try column(name, as: Double.self) }

    /// The values of the column `name` as text (numbers and dates formatted by MOLAP), `nil` where null.
    public func strings(_ name: String) throws -> [String?] { try column(name, as: String.self) }

    // MARK: rows

    /// The first `n` rows.
    public func head(_ n: Int = 5) throws -> DataFrame { try DataFrame(owning: molap_head(handle, Int64(n))) }

    /// The last `n` rows.
    public func tail(_ n: Int = 5) throws -> DataFrame { try DataFrame(owning: molap_tail(handle, Int64(n))) }

    /// `length` rows from the row `offset`.
    public func slice(offset: Int, length: Int) throws -> DataFrame {
        try DataFrame(owning: molap_slice(handle, Int64(offset), Int64(length)))
    }

    /// The rows for which the `expression` is true (`"price > 100 AND city = 'Zurich'"`).
    public func filter(_ expression: String) throws -> DataFrame {
        try DataFrame(owning: expression.withCString { molap_filter(handle, $0) })
    }

    /// The rows sorted by the columns `names`, each in descending order where `descending` says so (empty: all
    /// ascending). The sort is stable.
    public func sorted(by names: [String], descending: [Bool] = []) throws -> DataFrame {
        guard descending.isEmpty || descending.count == names.count else {
            throw MOLAPError("\(names.count) columns to sort by, \(descending.count) flags of descending")
        }
        let flags = descending.map { UInt8($0 ? 1 : 0) }
        return try DataFrame(owning: withCStrings(names) { p in
            flags.isEmpty
                ? molap_sort(handle, p, nil, Int32(names.count))
                : flags.withUnsafeBufferPointer { molap_sort(handle, p, $0.baseAddress, Int32(names.count)) }
        })
    }

    /// The rows sorted by the column `name`.
    public func sorted(by name: String, descending: Bool = false) throws -> DataFrame {
        try sorted(by: [name], descending: [descending])
    }

    /// The rows with distinct values of the columns `subset` (of all if none), the first of each.
    public func unique(_ subset: String...) throws -> DataFrame { try unique(subset) }

    public func unique(_ subset: [String]) throws -> DataFrame {
        try DataFrame(owning: withCStrings(subset) { molap_unique(handle, $0, Int32(subset.count)) })
    }

    /// The rows without a null in the columns `subset` (in any column if none).
    public func droppingNulls(_ subset: String...) throws -> DataFrame { try droppingNulls(subset) }

    public func droppingNulls(_ subset: [String]) throws -> DataFrame {
        try DataFrame(owning: withCStrings(subset) { molap_drop_nulls(handle, $0, Int32(subset.count)) })
    }

    /// The nulls of the column `name` replaced by the number `value`, converted to the type of the column (an
    /// integer column refuses a value that is not a whole number).
    public func fillingNulls(_ name: String, with value: Double) throws -> DataFrame {
        try DataFrame(owning: name.withCString { molap_fill_null_f64(handle, $0, value) })
    }

    /// The nulls of the column `name` replaced by the integer `value`, converted to the type of the column.
    public func fillingNulls(_ name: String, with value: Int) throws -> DataFrame {
        try DataFrame(owning: name.withCString { molap_fill_null_i64(handle, $0, Int64(value)) })
    }

    /// The nulls of the column `name` (of booleans) replaced by `value`.
    public func fillingNulls(_ name: String, with value: Bool) throws -> DataFrame {
        try DataFrame(owning: name.withCString { molap_fill_null_bool(handle, $0, value ? 1 : 0) })
    }

    /// The nulls of the column `name` replaced by the text `value`.
    public func fillingNulls(_ name: String, with value: String) throws -> DataFrame {
        try DataFrame(owning: name.withCString { n in value.withCString { molap_fill_null_str(handle, n, $0) } })
    }

    // MARK: columns

    /// The columns `names`, in that order.
    public func selecting(_ names: String...) throws -> DataFrame { try selecting(names) }

    public func selecting(_ names: [String]) throws -> DataFrame {
        try DataFrame(owning: withCStrings(names) { molap_select(handle, $0, Int32(names.count)) })
    }

    /// The frame without the columns `names`.
    public func dropping(_ names: String...) throws -> DataFrame { try dropping(names) }

    public func dropping(_ names: [String]) throws -> DataFrame {
        try DataFrame(owning: withCStrings(names) { molap_drop(handle, $0, Int32(names.count)) })
    }

    /// The frame with the column `name` named `newName`.
    public func renaming(_ name: String, to newName: String) throws -> DataFrame {
        try DataFrame(owning: name.withCString { f in newName.withCString { molap_rename(handle, f, $0) } })
    }

    /// The frame with the column `name` computed by the `expression` (`"price * quantity"`), in place of a column of
    /// that name or after the others.
    public func withColumn(_ name: String, _ expression: String) throws -> DataFrame {
        try DataFrame(owning: name.withCString { n in expression.withCString { molap_with_column(handle, n, $0) } })
    }

    // MARK: groups, joins

    /// The rows grouped by the values of the columns `keys`, to aggregate with ``GroupedDataFrame/agg(_:)-([String])``.
    public func grouped(by keys: String...) -> GroupedDataFrame { GroupedDataFrame(frame: self, keys: keys) }

    public func grouped(by keys: [String]) -> GroupedDataFrame { GroupedDataFrame(frame: self, keys: keys) }

    /// The rows of this frame joined with those of `other` whose columns `on` (of this frame) and `rightOn` (of
    /// `other`, the same names if nil) are equal. A column of `other` with a name of this frame gets the `suffix`
    /// (`_right` if nil).
    public func joined(
        _ other: DataFrame, on: [String], rightOn: [String]? = nil, kind: JoinKind = .inner, suffix: String? = nil
    ) throws -> DataFrame {
        if let rightOn, rightOn.count != on.count {
            throw MOLAPError("\(on.count) left keys, \(rightOn.count) right keys")
        }
        let handle = withCStrings(on) { left in
            withOptionalCStrings(rightOn) { right in
                kind.rawValue.withCString { how in
                    withOptionalCString(suffix) { suffix in
                        molap_join(self.handle, other.handle, left, right, Int32(on.count), how, suffix)
                    }
                }
            }
        }
        return try DataFrame(owning: handle)
    }

    /// As ``joined(_:on:rightOn:kind:suffix:)``, on the one column `on`.
    public func joined(_ other: DataFrame, on: String, kind: JoinKind = .inner, suffix: String? = nil) throws -> DataFrame {
        try joined(other, on: [on], kind: kind, suffix: suffix)
    }

    /// The rows of the `frames` one after the other (the columns of all of them, null where a frame lacks one).
    public static func concat(_ frames: [DataFrame]) throws -> DataFrame {
        let handles: [OpaquePointer?] = frames.map { $0.handle }
        return try withExtendedLifetime(frames) {
            try DataFrame(owning: handles.withUnsafeBufferPointer { molap_concat($0.baseAddress, Int32(frames.count)) })
        }
    }

    /// The rows of this frame then those of `other`.
    public func appending(_ other: DataFrame) throws -> DataFrame { try DataFrame.concat([self, other]) }

    // MARK: reshaping and statistics

    /// A row per distinct value of the `index` columns, a column per distinct value of the column `columns`, the
    /// values of the column `values` aggregated.
    public func pivot(index: [String], columns: String, values: String, aggregate: Aggregate = .sum) throws -> DataFrame {
        let handle = withCStrings(index) { i in
            columns.withCString { c in
                values.withCString { v in
                    aggregate.rawValue.withCString { molap_pivot(self.handle, i, Int32(index.count), c, v, $0) }
                }
            }
        }
        return try DataFrame(owning: handle)
    }

    /// The columns `values` (all but `ids` if empty) gathered into two columns, `variableName` (the name of the
    /// column) and `valueName`: a row per row and column.
    public func melt(
        ids: [String], values: [String] = [], variableName: String = "variable", valueName: String = "value"
    ) throws -> DataFrame {
        let handle = withCStrings(ids) { i in
            withCStrings(values) { v in
                variableName.withCString { vn in
                    valueName.withCString {
                        molap_melt(self.handle, i, Int32(ids.count), v, Int32(values.count), vn, $0)
                    }
                }
            }
        }
        return try DataFrame(owning: handle)
    }

    /// Each distinct value of the column `name` with its number of rows (`count`), the most frequent first.
    public func valueCounts(_ name: String) throws -> DataFrame {
        try DataFrame(owning: name.withCString { molap_value_counts(handle, $0) })
    }

    /// A row per column: its name, type, count, unique values, nulls, most frequent value and its frequency, and for
    /// the numeric columns the mean, standard deviation, minimum, quartiles and maximum.
    public func describe() throws -> DataFrame { try DataFrame(owning: molap_describe(handle)) }

    /// A copy held in columns: a view (a filter, a sort…) computed once, independent of its source.
    public func collect() throws -> DataFrame { try DataFrame(owning: molap_collect(handle)) }

    // MARK: output

    /// The frame as a table of text, at most `maxRows` rows.
    public func text(maxRows: Int = 10) -> String {
        takeString(molap_to_text(handle, Int32(clamping: maxRows))) ?? ""
    }

    /// The frame as a table of text (at most 10 rows).
    public var description: String {
        var t = text()
        while t.hasSuffix("\n") { t.removeLast() }
        return t
    }

    public var debugDescription: String { "DataFrame: \(height) rows × \(width) columns\n\(description)" }

    /// The frame as CSV text.
    public func csv() throws -> String {
        guard let s = takeString(molap_to_csv(handle)) else { throw MOLAPError.last() }
        return s
    }

    /// The frame as a JSON array of objects.
    public func json() throws -> String {
        guard let s = takeString(molap_to_json(handle)) else { throw MOLAPError.last() }
        return s
    }

    /// The frame as the bytes of a Parquet file.
    public func parquet() throws -> Data {
        var length: Int64 = 0
        guard let p = molap_to_parquet(handle, &length) else { throw MOLAPError.last() }
        defer { molap_bytes_free(p) }
        return Data(bytes: p, count: Int(length))
    }

    /// Writes the frame as CSV to the file at `path`.
    public func writeCSV(to path: String) throws {
        try check(path.withCString { molap_write_csv_file(handle, $0) })
    }

    /// Writes the frame as CSV to the file at `url`.
    public func writeCSV(to url: URL) throws { try writeCSV(to: url.path) }

    /// Writes the frame as a Parquet file at `path`.
    public func writeParquet(to path: String) throws {
        try check(path.withCString { molap_write_parquet_file(handle, $0) })
    }

    /// Writes the frame as a Parquet file at `url`.
    public func writeParquet(to url: URL) throws { try writeParquet(to: url.path) }
}

/// The rows of a frame grouped by the values of key columns (``DataFrame/grouped(by:)-([String])``).
public struct GroupedDataFrame: Sendable {
    let frame: DataFrame
    let keys: [String]

    /// A row per group with the `aggregations`: each `"function(column)"` or `"function(column) as name"`, the
    /// function one of `sum`, `mean`, `min`, `max`, `median`, `std`, `var`, `first`, `count` (`"count()"`),
    /// `n_unique`. A column is named after its source column (the function for `count`) unless named.
    public func agg(_ aggregations: [String]) throws -> DataFrame {
        let handle = withCStrings(keys) { k in
            withCStrings(aggregations) { a in
                molap_group_by(frame.handle, k, Int32(keys.count), a, Int32(aggregations.count))
            }
        }
        return try DataFrame(owning: handle)
    }

    public func agg(_ aggregations: String...) throws -> DataFrame { try agg(aggregations) }

    /// A row per group with its number of rows, in a column `count`.
    public func count() throws -> DataFrame { try agg("count()") }
}

/// The version of the MOLAP library linked.
public var molapVersion: String { takeString(molap_version()) ?? "" }

// MARK: helpers

func cDelimiter(_ c: Character) throws -> CChar {
    guard let a = c.asciiValue else { throw MOLAPError("not an ASCII delimiter: \(c)") }
    return CChar(bitPattern: a)
}

func check(_ status: Int32) throws {
    if status < 0 { throw MOLAPError.last() }
}

/// The string `p` (malloc'ed by the library), released; nil if NULL.
func takeString(_ p: UnsafeMutablePointer<CChar>?) -> String? {
    guard let p else { return nil }
    defer { molap_string_free(p) }
    return String(cString: p)
}

/// Calls `body` with a C array of the C strings of `strings` (NULL if empty), valid during the call.
func withCStrings<R>(_ strings: [String], _ body: (UnsafePointer<UnsafePointer<CChar>?>?) -> R) -> R {
    if strings.isEmpty { return body(nil) }
    let copies = strings.map { strdup($0) }
    defer { copies.forEach { free($0) } }
    let pointers = copies.map { UnsafePointer<CChar>($0) }
    return pointers.withUnsafeBufferPointer { body($0.baseAddress) }
}

func withOptionalCStrings<R>(_ strings: [String]?, _ body: (UnsafePointer<UnsafePointer<CChar>?>?) -> R) -> R {
    guard let strings else { return body(nil) }
    return withCStrings(strings, body)
}

func withOptionalCString<R>(_ s: String?, _ body: (UnsafePointer<CChar>?) -> R) -> R {
    guard let s else { return body(nil) }
    return s.withCString { body($0) }
}
