// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

// SQL over frames: DataFrame.sql(_:) on one frame, SQLContext for several.
import CMOLAP
import Foundation

extension DataFrame {
    /// The result of the SQL `query` over this frame, the table `self`:
    /// `try sales.sql("SELECT city, SUM(units) AS units FROM self GROUP BY city ORDER BY units DESC")`.
    ///
    /// SELECT (DISTINCT), joins, WHERE, GROUP BY, HAVING, ORDER BY, LIMIT and OFFSET, UNION, EXCEPT and INTERSECT,
    /// subqueries in FROM and WITH; an invalid or unsupported query throws a ``MOLAPError`` saying why and where.
    public func sql(_ query: String) throws -> DataFrame {
        try DataFrame(owning: query.withCString { molap_sql(handle, $0) })
    }
}

/// Frames registered under names, to query together in SQL; released when the last reference goes.
///
/// ```swift
/// let sql = try SQLContext(["sales": sales, "cantons": cantons])
/// let result = try sql.execute("SELECT c.canton, SUM(s.units) FROM sales s JOIN cantons c ON s.city = c.city GROUP BY 1")
/// ```
/// The context keeps the frames registered: they stay valid when the `DataFrame`s are released.
public final class SQLContext {
    let handle: OpaquePointer

    /// An empty context.
    public init() throws {
        guard let handle = molap_context_new() else { throw MOLAPError.last() }
        self.handle = handle
    }

    /// A context of the `tables`, registered in order.
    public convenience init(_ tables: KeyValuePairs<String, DataFrame>) throws {
        try self.init()
        for (name, frame) in tables { try register(frame, as: name) }
    }

    deinit {
        molap_context_free(handle)
    }

    /// Registers `frame` as the table `name` (in place of a table of that name); returns the context, to chain.
    @discardableResult
    public func register(_ frame: DataFrame, as name: String) throws -> SQLContext {
        try check(withExtendedLifetime(frame) { name.withCString { molap_context_register(handle, $0, frame.handle) } })
        return self
    }

    /// Removes the table `name`; false if there was none.
    @discardableResult
    public func unregister(_ name: String) throws -> Bool {
        let status = name.withCString { molap_context_unregister(handle, $0) }
        try check(status)
        return status == 1
    }

    /// The names of the tables, in the order they were registered.
    public var tables: [String] {
        guard let text = takeString(molap_context_tables(handle)), !text.isEmpty else { return [] }
        return text.split(separator: "\n", omittingEmptySubsequences: false).map(String.init)
    }

    /// The result of the SQL `query` over the tables.
    public func execute(_ query: String) throws -> DataFrame {
        try DataFrame(owning: query.withCString { molap_context_execute(handle, $0) })
    }
}
