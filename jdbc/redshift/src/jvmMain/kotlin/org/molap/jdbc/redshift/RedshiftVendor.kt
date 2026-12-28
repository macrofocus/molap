/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.redshift

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.urlHost

/**
 * Amazon Redshift, with a user name and password (the IAM sign-ins need the AWS SDK, not downloaded); the driver downloaded.
 *
 * @author Luc Girardin
 */
class RedshiftVendor : JdbcVendor {
    override val id = "redshift"
    override val title = "Amazon Redshift"
    override val family = "redshift"
    override val driverClass = "com.amazon.redshift.jdbc42.Driver"
    override val driverDownload = "redshift"
    override val urlPrefixes = listOf("jdbc:redshift:")
    override val productNames = listOf("redshift")
    override val defaultPort = 5439
    override val dialect: SqlDialect = RedshiftDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: "jdbc:redshift://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"
}

/**
 * The SQL of Amazon Redshift, whose results are streamed within a transaction, as those of PostgreSQL.
 *
 * @author Luc Girardin
 */
object RedshiftDialect : SqlDialect("redshift") {
    // As PostgreSQL, whose driver it derives from
    override val streamsInTransaction: Boolean get() = true
    override val systemSchemas: Set<String> = setOf("information_schema", "pg_catalog", "pg_internal", "pg_automv")

    override fun isSystem(schema: String?, name: String): Boolean =
        super.isSystem(schema, name) || schema?.lowercase()?.let { it.startsWith("pg_temp") || it.startsWith("pg_toast") } == true
}
