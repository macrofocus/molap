/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.hive

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.urlHost

/**
 * Apache Hive and the Spark Thrift Server (HiveServer2); the driver (48 MB) downloaded.
 *
 * @author Luc Girardin
 */
class HiveVendor : JdbcVendor {
    override val id = "hive"
    override val title = "Apache Hive / Spark Thrift"
    override val family = "hive"
    override val driverClass = "org.apache.hive.jdbc.HiveDriver"
    override val driverDownload = "hive"
    override val urlPrefixes = listOf("jdbc:hive2:")
    override val productNames = listOf("apache hive", "hive", "spark sql")
    override val defaultPort = 10000
    override val dialect: SqlDialect = HiveDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: "jdbc:hive2://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"
}

/**
 * The SQL of Apache Hive.
 *
 * @author Luc Girardin
 */
object HiveDialect : SqlDialect("hive") {
    override val systemSchemas: Set<String> = setOf("information_schema", "sys")

    override fun textLength(expression: String): String = "LENGTH($expression)"

    override fun binaryLength(expression: String): String = "LENGTH($expression)"
}
