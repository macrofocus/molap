/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.databricks

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect

/**
 * Databricks SQL: the host of the workspace, the schema as the database, the `httpPath` of the warehouse among the
 * driver properties, a personal access token as the password (user `token`); the driver (40 MB) downloaded.
 *
 * @author Luc Girardin
 */
class DatabricksVendor : JdbcVendor {
    override val id = "databricks"
    override val title = "Databricks"
    override val family = "databricks"
    override val driverClass = "com.databricks.client.jdbc.Driver"
    override val driverDownload = "databricks"
    override val urlPrefixes = listOf("jdbc:databricks:")
    override val productNames = listOf("databricks", "spark sql", "sparksql")
    override val defaultPort = 443
    override val dialect: SqlDialect = DatabricksDialect

    override fun url(settings: ConnectionSettings): String {
        settings.url?.takeIf { it.isNotBlank() }?.let { return it }
        val schema = settings.database.trim().ifEmpty { "default" }
        val httpPath = settings.properties["httpPath"]?.let { ";httpPath=$it" }.orEmpty()
        return "jdbc:databricks://${settings.host.trim()}:${settings.port ?: defaultPort}/$schema;transportMode=http;ssl=1;AuthMech=3$httpPath"
    }
}

/**
 * The SQL of Databricks.
 *
 * @author Luc Girardin
 */
object DatabricksDialect : SqlDialect("databricks") {
    override val systemSchemas: Set<String> = setOf("information_schema")

    override fun textLength(expression: String): String = "LENGTH($expression)"

    override fun binaryLength(expression: String): String = "OCTET_LENGTH($expression)"
}
