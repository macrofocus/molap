/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.duckdb

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.VendorKind
import java.io.File

/**
 * DuckDB database files, opened read-only; the driver (80 MB, with its native libraries) downloaded.
 *
 * @author Luc Girardin
 */
class DuckDbVendor : JdbcVendor {
    override val id = "duckdb"
    override val title = "DuckDB"
    override val family = "duckdb"
    override val driverClass = "org.duckdb.DuckDBDriver"
    override val driverDownload = "duckdb"
    override val urlPrefixes = listOf("jdbc:duckdb:")
    override val productNames = listOf("duckdb")
    override val kind = VendorKind.File
    override val fileExtensions = listOf("duckdb", "ddb")
    override val dialect: SqlDialect = DuckDbDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: ("jdbc:duckdb:" + File(settings.file ?: settings.database).absolutePath)

    /** Files read-only; a database in memory cannot be. */
    override fun connectionProperties(url: String): Map<String, String> {
        val path = url.removePrefix("jdbc:duckdb:").substringBefore('?')
        return if (path.isEmpty() || path == ":memory:" || path.startsWith(":memory:")) emptyMap() else mapOf("duckdb.read_only" to "true")
    }
}

/**
 * The SQL of DuckDB.
 *
 * @author Luc Girardin
 */
object DuckDbDialect : SqlDialect("duckdb") {
    override val systemSchemas: Set<String> = setOf("information_schema", "pg_catalog")
}
