/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.postgresql

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.SslMode
import org.molap.jdbc.SslSettings
import org.molap.jdbc.urlHost

/**
 * PostgreSQL, and the databases speaking its protocol through its driver.
 *
 * @author Luc Girardin
 */
class PostgreSqlVendor : JdbcVendor {
    override val id = "postgresql"
    override val title = "PostgreSQL"
    override val family = "postgresql"
    override val driverClass = "org.postgresql.Driver"
    override val urlPrefixes = listOf("jdbc:postgresql:")
    override val productNames = listOf("postgresql")
    override val defaultPort = 5432
    override val dialect: SqlDialect = PostgreSqlDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() }
            ?: "jdbc:postgresql://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"

    override fun sslProperties(ssl: SslSettings): Map<String, String> = postgreSqlSsl(ssl)
}

/** The encryption of the driver of PostgreSQL (CockroachDB, Greenplum too). */
internal fun postgreSqlSsl(ssl: SslSettings): Map<String, String> = buildMap {
    put("sslmode", when (ssl.mode) {
        SslMode.Disabled -> "disable"
        SslMode.Required -> "require"
        SslMode.Verified -> "verify-full"
    })
    ssl.caFile?.takeIf { it.isNotBlank() }?.let { put("sslrootcert", it) }
}

/**
 * The SQL of PostgreSQL, whose results are streamed within a transaction.
 *
 * @author Luc Girardin
 */
object PostgreSqlDialect : SqlDialect("postgresql") {
    // The driver reads the whole result at once outside a transaction
    override val streamsInTransaction: Boolean get() = true
    override val systemSchemas: Set<String> = setOf("information_schema", "pg_catalog")

    override fun isSystem(schema: String?, name: String): Boolean =
        super.isSystem(schema, name) || schema?.lowercase()?.let { it.startsWith("pg_temp") || it.startsWith("pg_toast") } == true
}

/**
 * CockroachDB, through the driver of PostgreSQL (its port 26257).
 *
 * @author Luc Girardin
 */
class CockroachVendor : JdbcVendor {
    override val id = "cockroachdb"
    override val title = "CockroachDB"
    override val family = "postgresql"
    override val driverClass = "org.postgresql.Driver"
    // Its URLs are those of PostgreSQL: found by the product name of the connection only
    override val urlPrefixes: List<String> = emptyList()
    override val productNames = listOf("cockroachdb")
    override val defaultPort = 26257
    override val dialect: SqlDialect = PostgreSqlDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() }
            ?: "jdbc:postgresql://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"

    override fun sslProperties(ssl: SslSettings): Map<String, String> = postgreSqlSsl(ssl)
}

/**
 * Greenplum, through the driver of PostgreSQL.
 *
 * @author Luc Girardin
 */
class GreenplumVendor : JdbcVendor {
    override val id = "greenplum"
    override val title = "Greenplum"
    override val family = "postgresql"
    override val driverClass = "org.postgresql.Driver"
    override val urlPrefixes: List<String> = emptyList()
    override val productNames = listOf("greenplum")
    override val defaultPort = 5432
    override val dialect: SqlDialect = PostgreSqlDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() }
            ?: "jdbc:postgresql://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"

    override fun sslProperties(ssl: SslSettings): Map<String, String> = postgreSqlSsl(ssl)
}
