/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

/**
 * What differs between databases in the SQL written for them and in the way their results are read. The defaults are
 * standard SQL; the vendor modules override what their databases do otherwise.
 *
 * @author Luc Girardin
 */
open class SqlDialect(val id: String) {
    /**
     * Whether the types of the columns are affinities of their declared names (SQLite: 64-bit integers whatever the
     * declared size, dates stored as texts or numbers).
     */
    open val typesByAffinity: Boolean get() = false

    /** Whether the databases of a server are its catalogs, qualifying the tables as schemas would (MySQL). */
    open val catalogsAreSchemas: Boolean get() = false

    /** Whether the rows of a result are fetched as they are read only in a transaction (PostgreSQL). */
    open val streamsInTransaction: Boolean get() = false

    /** Whether a query stopped before its last row is cancelled, rather than closed (which reads its remaining rows). */
    open val cancelsToStop: Boolean get() = false

    /** COUNT, as a 64-bit integer. */
    open fun count(argument: String): String = "COUNT($argument)"

    /** The mean of [expression] as a floating-point number. */
    open fun mean(expression: String): String = "AVG(CAST($expression AS DOUBLE PRECISION))"

    /** The number of characters of a text. */
    open fun textLength(expression: String): String = "CHAR_LENGTH($expression)"

    /** The number of bytes of a binary value. */
    open fun binaryLength(expression: String): String = "OCTET_LENGTH($expression)"

    /** The schemas of the database itself, lower case, whose tables are not those of the users. */
    open val systemSchemas: Set<String> get() = SYSTEM_SCHEMAS

    /** Whether the table [name] of [schema] belongs to the database itself. */
    open fun isSystem(schema: String?, name: String): Boolean = schema?.lowercase()?.let { it in systemSchemas } == true

    override fun toString(): String = id

    companion object {
        /** Those of every vendor, for the databases of none. */
        private val SYSTEM_SCHEMAS = setOf("information_schema", "pg_catalog", "sys", "mysql", "performance_schema")

        /** The dialect of the databases without a vendor module. */
        val Default: SqlDialect = SqlDialect("sql")
    }
}
