// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

import CMOLAP
import Foundation

/// A type whose values make a column of MOLAP, and that a column can be read as: `Double`, `Int` (64 bits), `Int32`,
/// `Int64`, `Bool`, `String`, ``CalendarDate`` (a `date` column) and `Date` (a `datetime` column, in UTC).
public protocol ColumnElement {
    /// Adds the column `name` of the `values` (nil: null) to a builder of the C library.
    static func add(_ values: [Self?], name: String, to builder: OpaquePointer) -> Int32
    /// The values of the column `name` of `frame`, converted, nil where null.
    static func read(_ frame: DataFrame, _ name: String) throws -> [Self?]
}

/// A value of a column: a ``ColumnElement`` or an optional one (nil is null).
public protocol ColumnValue {
    associatedtype Base: ColumnElement
    var columnElement: Base? { get }
}

extension Optional: ColumnValue where Wrapped: ColumnElement {
    public var columnElement: Wrapped? { self }
}

/// The values of a column: an array of ``ColumnValue``s.
public protocol ColumnValues {
    var count: Int { get }
    func add(name: String, to builder: OpaquePointer) -> Int32
}

extension Array: ColumnValues where Element: ColumnValue {
    public func add(name: String, to builder: OpaquePointer) -> Int32 {
        Element.Base.add(map(\.columnElement), name: name, to: builder)
    }
}

/// A named column of values, to build a frame with ``DataFrame/init(columns:)``.
public struct Column {
    public let name: String
    public let values: any ColumnValues

    public init(_ name: String, _ values: any ColumnValues) {
        self.name = name
        self.values = values
    }
}

/// The values and validity (1 where not null) of optional values; validity nil when none is null.
private func split<T>(_ values: [T?], _ zero: T) -> ([T], [UInt8]?) {
    let plain = values.map { $0 ?? zero }
    return (plain, values.contains { $0 == nil } ? values.map { $0 == nil ? 0 : 1 } : nil)
}

private func addNumbers<T>(
    _ values: [T?], _ zero: T, _ name: String, _ builder: OpaquePointer,
    _ add: (OpaquePointer, UnsafePointer<CChar>, UnsafePointer<T>, UnsafePointer<UInt8>?) -> Int32
) -> Int32 {
    var (plain, validity) = split(values, zero)
    if plain.isEmpty { plain = [zero] } // the library refuses a NULL array, even for an empty column
    return name.withCString { n in
        plain.withUnsafeBufferPointer { v in
            if let validity {
                return validity.withUnsafeBufferPointer { add(builder, n, v.baseAddress!, $0.baseAddress) }
            }
            return add(builder, n, v.baseAddress!, nil)
        }
    }
}

extension FixedWidthInteger {
    /// Adds the column `name` of the `values` with the adder `add` of the C library.
    static func addValues(
        _ values: [Self?], name: String, to builder: OpaquePointer,
        _ add: (OpaquePointer, UnsafePointer<CChar>, UnsafePointer<Self>, UnsafePointer<UInt8>?) -> Int32
    ) -> Int32 {
        addNumbers(values, 0, name, builder, add)
    }

    /// The values of the column `name` read by the reader `read` of the C library, nil where null.
    static func readValues(
        _ frame: DataFrame, _ name: String,
        _ read: (OpaquePointer, UnsafePointer<CChar>, UnsafeMutablePointer<Self>, UnsafeMutablePointer<UInt8>) -> Int32
    ) throws -> [Self?] {
        try readNumbers(frame, name, 0, read)
    }
}

/// Reads a column of numbers with the reader of the C library, then makes them optional.
private func readNumbers<T>(
    _ frame: DataFrame, _ name: String, _ zero: T,
    _ read: (OpaquePointer, UnsafePointer<CChar>, UnsafeMutablePointer<T>, UnsafeMutablePointer<UInt8>) -> Int32
) throws -> [T?] {
    let height = frame.height
    var values = [T](repeating: zero, count: Swift.max(height, 1))
    var valid = [UInt8](repeating: 0, count: Swift.max(height, 1))
    let status = name.withCString { n in
        values.withUnsafeMutableBufferPointer { v in
            valid.withUnsafeMutableBufferPointer { read(frame.handle, n, v.baseAddress!, $0.baseAddress!) }
        }
    }
    try check(status)
    return (0..<height).map { valid[$0] != 0 ? values[$0] : nil }
}

extension Double: ColumnElement, ColumnValue {
    public var columnElement: Double? { self }
    public static func add(_ values: [Double?], name: String, to builder: OpaquePointer) -> Int32 {
        addNumbers(values, 0, name, builder) { molap_builder_add_f64($0, $1, $2, $3) }
    }
    public static func read(_ frame: DataFrame, _ name: String) throws -> [Double?] {
        try readNumbers(frame, name, 0.0) { molap_column_f64($0, $1, $2, $3) }
    }
}

extension Int32: ColumnElement, ColumnValue {
    public var columnElement: Int32? { self }
    public static func add(_ values: [Int32?], name: String, to builder: OpaquePointer) -> Int32 {
        addNumbers(values, 0, name, builder) { molap_builder_add_i32($0, $1, $2, $3) }
    }
    public static func read(_ frame: DataFrame, _ name: String) throws -> [Int32?] {
        try readNumbers(frame, name, Int32(0)) { molap_column_i32($0, $1, $2, $3) }
    }
}

extension Int64: ColumnElement, ColumnValue {
    public var columnElement: Int64? { self }
    public static func add(_ values: [Int64?], name: String, to builder: OpaquePointer) -> Int32 {
        addNumbers(values, 0, name, builder) { molap_builder_add_i64($0, $1, $2, $3) }
    }
    public static func read(_ frame: DataFrame, _ name: String) throws -> [Int64?] {
        try readNumbers(frame, name, Int64(0)) { molap_column_i64($0, $1, $2, $3) }
    }
}

/// `Int` is 64 bits: an `i64` column.
extension Int: ColumnElement, ColumnValue {
    public var columnElement: Int? { self }
    public static func add(_ values: [Int?], name: String, to builder: OpaquePointer) -> Int32 {
        Int64.add(values.map { $0.map(Int64.init) }, name: name, to: builder)
    }
    public static func read(_ frame: DataFrame, _ name: String) throws -> [Int?] {
        try Int64.read(frame, name).map { $0.map(Int.init) }
    }
}

extension Bool: ColumnElement, ColumnValue {
    public var columnElement: Bool? { self }
    public static func add(_ values: [Bool?], name: String, to builder: OpaquePointer) -> Int32 {
        addNumbers(values.map { $0.map { $0 ? UInt8(1) : 0 } }, 0, name, builder) { molap_builder_add_bool($0, $1, $2, $3) }
    }
    public static func read(_ frame: DataFrame, _ name: String) throws -> [Bool?] {
        try readNumbers(frame, name, UInt8(0)) { molap_column_bool($0, $1, $2, $3) }.map { $0.map { $0 != 0 } }
    }
}

extension String: ColumnElement, ColumnValue {
    public var columnElement: String? { self }
    public static func add(_ values: [String?], name: String, to builder: OpaquePointer) -> Int32 {
        let copies = values.map { $0.map { strdup($0) } ?? nil }
        defer { copies.forEach { free($0) } }
        var pointers = copies.map { $0.map { UnsafePointer<CChar>($0) } }
        if pointers.isEmpty { pointers = [nil] } // the library refuses a NULL array, even for an empty column
        return name.withCString { n in pointers.withUnsafeBufferPointer { molap_builder_add_str(builder, n, $0.baseAddress) } }
    }
    public static func read(_ frame: DataFrame, _ name: String) throws -> [String?] {
        let height = frame.height
        var offsets = [Int64](repeating: 0, count: height + 1)
        var valid = [UInt8](repeating: 0, count: Swift.max(height, 1))
        let buffer = name.withCString { n in
            offsets.withUnsafeMutableBufferPointer { o in
                valid.withUnsafeMutableBufferPointer { molap_column_str(frame.handle, n, o.baseAddress, $0.baseAddress) }
            }
        }
        guard let buffer else { throw MOLAPError.last() }
        defer { molap_string_free(buffer) }
        return buffer.withMemoryRebound(to: UInt8.self, capacity: Int(offsets[height])) { bytes in
            (0..<height).map { i in
                guard valid[i] != 0 else { return nil }
                let start = Int(offsets[i])
                let length = Int(offsets[i + 1]) - start
                return String(decoding: UnsafeBufferPointer(start: bytes + start, count: length), as: UTF8.self)
            }
        }
    }
}

/// The handle of a frame of the `columns`, or NULL (the error left to molap_last_error).
func build(_ columns: [Column]) throws -> OpaquePointer? {
    let rows = columns.first?.values.count ?? 0
    if let c = columns.first(where: { $0.values.count != rows }) {
        throw MOLAPError(
            "the columns of a frame must have the same length: '\(columns[0].name)' has \(rows) values, '\(c.name)' \(c.values.count)"
        )
    }
    var seen = Set<String>()
    if let c = columns.first(where: { !seen.insert($0.name).inserted }) {
        throw MOLAPError("two columns named '\(c.name)'") // the library would take both
    }
    guard let rows32 = Int32(exactly: rows) else { throw MOLAPError("too many rows for MOLAP: \(rows)") }
    guard let builder = molap_builder_new(rows32) else { throw MOLAPError.last() }
    for column in columns where column.values.add(name: column.name, to: builder) < 0 {
        let error = MOLAPError.last()
        molap_builder_free(builder)
        throw error
    }
    return molap_builder_finish(builder)
}
