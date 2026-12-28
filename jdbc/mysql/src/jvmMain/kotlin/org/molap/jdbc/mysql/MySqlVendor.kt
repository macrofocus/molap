/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.mysql

import org.molap.jdbc.ColumnReader
import org.molap.jdbc.ColumnReaders
import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.DriverRef
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.SslMode
import org.molap.jdbc.SslSettings
import org.molap.jdbc.urlHost
import java.sql.ResultSetMetaData

/**
 * MySQL, read with the driver of MariaDB (LGPL, a dependency), which connects to MySQL 8 too; MySQL Connector/J
 * is under the GPL. Its URLs (`jdbc:mysql:`) are given to the driver as `jdbc:mariadb:`.
 *
 * @author Luc Girardin
 */
class MySqlVendor : JdbcVendor {
    override val id = "mysql"
    override val title = "MySQL"
    override val family = "mysql"
    override val driverClass = MARIADB_DRIVER
    override val urlPrefixes = listOf("jdbc:mysql:")
    override val productNames = listOf("mysql")
    override val defaultPort = 3306
    override val loginErrorCodes = setOf(ACCESS_DENIED)
    override val dialect: SqlDialect = MySqlDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: "jdbc:mysql://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"

    override fun driverUrl(url: String): String = "jdbc:mariadb:" + url.substring("jdbc:mysql:".length)

    override fun reader(metaData: ResultSetMetaData, column: Int): ColumnReader = mySqlReader(metaData, column)

    override fun sslProperties(ssl: SslSettings): Map<String, String> = mySqlSsl(ssl)

    /** MySQL Connector/J once the user downloaded it, else the bundled driver of MariaDB. */
    override val drivers: List<DriverRef> = listOf(
        DriverRef(CONNECTOR_J, "mysql-connector-j"),
        DriverRef(MARIADB_DRIVER) { driverUrl(it) },
    )
}

/**
 * The encryption of the drivers of MariaDB and MySQL Connector/J, which both read `sslMode` (each its own values) and
 * that of MariaDB `serverSslCert` (Connector/J checks against a key store, not a certificate).
 */
internal fun mySqlSsl(ssl: SslSettings): Map<String, String> = buildMap {
    put("sslMode", when (ssl.mode) {
        SslMode.Disabled -> "disable"
        SslMode.Required -> "trust"
        SslMode.Verified -> "verify-full"
    })
    ssl.caFile?.takeIf { it.isNotBlank() }?.let { put("serverSslCert", it) }
}

/** The geometries of MySQL and MariaDB: their SRID, then WKB. */
internal fun mySqlReader(metaData: ResultSetMetaData, column: Int): ColumnReader {
    val name = runCatching { metaData.getColumnTypeName(column) }.getOrNull().orEmpty().lowercase()
    return if (ColumnReaders.isGeometry(name)) ColumnReaders.geometryAfter(4) else ColumnReaders.of(metaData, column)
}

/**
 * MariaDB, through its own driver; the types and the encryption are read and set as for MySQL.
 *
 * @author Luc Girardin
 */
class MariaDbVendor : JdbcVendor {
    override val id = "mariadb"
    override val title = "MariaDB"
    override val family = "mysql"
    override val driverClass = MARIADB_DRIVER
    override val urlPrefixes = listOf("jdbc:mariadb:")

    override fun reader(metaData: ResultSetMetaData, column: Int): ColumnReader = mySqlReader(metaData, column)

    override fun sslProperties(ssl: SslSettings): Map<String, String> = mySqlSsl(ssl)
    override val productNames = listOf("mariadb")
    override val defaultPort = 3306
    override val loginErrorCodes = setOf(ACCESS_DENIED)
    override val dialect: SqlDialect = MySqlDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: "jdbc:mariadb://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"
}

/**
 * The SQL of MySQL and MariaDB, whose databases are catalogs rather than schemas.
 *
 * @author Luc Girardin
 */
object MySqlDialect : SqlDialect("mysql") {
    // The databases of a server are its catalogs
    override val catalogsAreSchemas: Boolean get() = true

    // Closing a streamed result reads its remaining rows
    override val cancelsToStop: Boolean get() = true
    override val systemSchemas: Set<String> = setOf("information_schema", "mysql", "performance_schema", "sys")

    // AVG of integers gives a decimal of few digits
    override fun mean(expression: String): String = "AVG($expression + 0E0)"
}

private const val MARIADB_DRIVER = "org.mariadb.jdbc.Driver"
private const val CONNECTOR_J = "com.mysql.cj.jdbc.Driver"
private const val ACCESS_DENIED = 1045

/**
 * Amazon Aurora MySQL: MySQL, its drivers.
 *
 * @author Luc Girardin
 */
class AuroraMySqlVendor : JdbcVendor {
    override val id = "aurora-mysql"
    override val title = "Amazon Aurora MySQL"
    override val family = "mysql"
    override val driverClass = MARIADB_DRIVER
    override val urlPrefixes: List<String> = emptyList()
    override val productNames: List<String> = emptyList()
    override val defaultPort = 3306
    override val loginErrorCodes = setOf(ACCESS_DENIED)
    override val dialect: SqlDialect = MySqlDialect

    private val mysql = MySqlVendor()

    override fun url(settings: ConnectionSettings): String = mysql.url(settings)

    override fun reader(metaData: ResultSetMetaData, column: Int): ColumnReader = mySqlReader(metaData, column)

    override fun sslProperties(ssl: SslSettings): Map<String, String> = mySqlSsl(ssl)

    override val drivers: List<DriverRef> get() = mysql.drivers
}
