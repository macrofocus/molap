/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.api

/**
 * SQL queries over frames registered under names, as Polars' `SQLContext`: `SqlContext().register("sales",
 * sales).register("cities", cities).execute("SELECT c.country, SUM(s.price) FROM sales s JOIN cities c ON s.city =
 * c.name GROUP BY 1")`. SELECT with joins, WHERE, GROUP BY, HAVING, ORDER BY, LIMIT, UNION, subqueries in FROM and
 * WITH; see [org.molap.sql.SqlContext] for what is supported. A query that is not valid or not supported fails with an
 * [org.molap.sql.SqlException] that says where.
 *
 * @author Luc Girardin
 */
class SqlContext {
    private val context = org.molap.sql.SqlContext()

    /** Registers the [frame] under the [name] (replacing any frame of that name); returns this context. */
    fun register(name: String, frame: Frame): SqlContext {
        context.register(name, frame.dataFrame)
        return this
    }

    /** Removes the frame registered under the [name]; whether there was one. */
    fun unregister(name: String): Boolean = context.unregister(name)

    /** The names of the frames registered, in the order of their registration. */
    fun tables(): Array<String> = context.tables().toTypedArray()

    /** The result of the [query]: a frame (a view of those registered where MOLAP has one). */
    fun execute(query: String): Frame = Frame(context.execute(query))
}
