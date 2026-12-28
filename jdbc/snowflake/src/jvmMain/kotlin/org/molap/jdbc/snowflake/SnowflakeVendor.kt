/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.snowflake

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import java.net.URLEncoder

/**
 * Snowflake: the host is that of the account (`<account>.snowflakecomputing.com`), the warehouse and role among the
 * driver properties; the driver (95 MB) downloaded. Its results read as JSON rather than Arrow, which needs
 * `--add-opens=java.base/java.nio=ALL-UNNAMED` (a property of Advanced changes it).
 *
 * @author Luc Girardin
 */
class SnowflakeVendor : JdbcVendor {
    override val id = "snowflake"
    override val title = "Snowflake"
    override val family = "snowflake"
    override val driverClass = "net.snowflake.client.jdbc.SnowflakeDriver"
    override val driverDownload = "snowflake"
    override val urlPrefixes = listOf("jdbc:snowflake:")
    override val productNames = listOf("snowflake")
    override val defaultPort = 443
    // Incorrect username or password
    override val loginErrorCodes = setOf(390100)
    override val dialect: SqlDialect = SnowflakeDialect

    override fun url(settings: ConnectionSettings): String {
        settings.url?.takeIf { it.isNotBlank() }?.let { return it }
        val port = settings.port?.takeIf { it != defaultPort }?.let { ":$it" }.orEmpty()
        val database = settings.database.trim().takeIf { it.isNotEmpty() }?.let { "?db=" + URLEncoder.encode(it, Charsets.UTF_8) }.orEmpty()
        return "jdbc:snowflake://${settings.host.trim()}$port/$database"
    }

    override fun connectionProperties(): Map<String, String> = mapOf("JDBC_QUERY_RESULT_FORMAT" to "JSON")
}

/**
 * The SQL of Snowflake.
 *
 * @author Luc Girardin
 */
object SnowflakeDialect : SqlDialect("snowflake") {
    override val systemSchemas: Set<String> = setOf("information_schema")

    override fun textLength(expression: String): String = "LENGTH($expression)"

    override fun binaryLength(expression: String): String = "LENGTH($expression)"
}
