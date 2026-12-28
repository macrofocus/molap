/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalJsExport::class)

package org.molap.api.js

/**
 * SQL queries over frames registered under names, as Polars' `SQLContext`:
 * `new SqlContext().register("sales", sales).register("cities", cities).execute("SELECT c.country, SUM(s.price) AS
 * total FROM sales s JOIN cities c ON s.city = c.name GROUP BY 1 ORDER BY total DESC")`. SELECT with joins, WHERE,
 * GROUP BY, HAVING, ORDER BY, LIMIT, UNION, subqueries in FROM and WITH; an invalid or unsupported query throws an
 * error that says where.
 *
 * @author Luc Girardin
 */
@JsExport
class SqlContext {
    private val context = org.molap.api.SqlContext()

    /** Registers the [frame] under the [name] (replacing any frame of that name); returns this context. */
    fun register(name: String, frame: DataFrame): SqlContext {
        context.register(name, frame.frame)
        return this
    }

    /** Removes the frame registered under the [name]; whether there was one. */
    fun unregister(name: String): Boolean = context.unregister(name)

    /** The names of the frames registered, in the order of their registration. */
    fun tables(): Array<String> = context.tables()

    /** The result of the [query]. */
    fun execute(query: String): DataFrame = DataFrame(context.execute(query))
}
