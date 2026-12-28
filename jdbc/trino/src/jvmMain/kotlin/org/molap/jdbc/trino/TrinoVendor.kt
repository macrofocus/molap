/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.trino

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.urlHost

/**
 * Trino (and Starburst): the catalog as the database (`catalog` or `catalog/schema`); the driver downloaded.
 *
 * @author Luc Girardin
 */
class TrinoVendor : JdbcVendor {
    override val id = "trino"
    override val title = "Trino"
    override val family = "trino"
    override val driverClass = "io.trino.jdbc.TrinoDriver"
    override val driverDownload = "trino"
    override val urlPrefixes = listOf("jdbc:trino:")
    override val productNames = listOf("trino")
    override val defaultPort = 8080
    override val dialect: SqlDialect = TrinoDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: "jdbc:trino://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"
}

/**
 * Presto: as Trino, with its own driver.
 *
 * @author Luc Girardin
 */
class PrestoVendor : JdbcVendor {
    override val id = "presto"
    override val title = "Presto"
    override val family = "trino"
    override val driverClass = "com.facebook.presto.jdbc.PrestoDriver"
    override val driverDownload = "presto"
    override val urlPrefixes = listOf("jdbc:presto:")
    override val productNames = listOf("presto")
    override val defaultPort = 8080
    override val dialect: SqlDialect = TrinoDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: "jdbc:presto://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"
}

/**
 * The SQL of Trino.
 *
 * @author Luc Girardin
 */
object TrinoDialect : SqlDialect("trino") {
    override val systemSchemas: Set<String> = setOf("information_schema", "system")

    override fun textLength(expression: String): String = "LENGTH($expression)"

    override fun binaryLength(expression: String): String = "LENGTH($expression)"
}
