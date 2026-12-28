/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.clickhouse

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.urlHost

/**
 * ClickHouse, through its HTTP interface; the driver downloaded.
 *
 * @author Luc Girardin
 */
class ClickHouseVendor : JdbcVendor {
    override val id = "clickhouse"
    override val title = "ClickHouse"
    override val family = "clickhouse"
    override val driverClass = "com.clickhouse.jdbc.Driver"
    override val driverDownload = "clickhouse"
    override val urlPrefixes = listOf("jdbc:clickhouse:", "jdbc:ch:")
    override val productNames = listOf("clickhouse")
    override val defaultPort = 8123
    // AUTHENTICATION_FAILED
    override val loginErrorCodes = setOf(516)
    override val dialect: SqlDialect = ClickHouseDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: "jdbc:clickhouse://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"
}

/**
 * The SQL of ClickHouse.
 *
 * @author Luc Girardin
 */
object ClickHouseDialect : SqlDialect("clickhouse") {
    override val systemSchemas: Set<String> = setOf("system", "information_schema")

    override fun mean(expression: String): String = "AVG(toFloat64($expression))"

    override fun textLength(expression: String): String = "lengthUTF8($expression)"

    override fun binaryLength(expression: String): String = "length($expression)"
}
