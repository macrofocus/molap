/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.db2

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.urlHost

/**
 * IBM Db2 (LUW, z/OS); the driver downloaded under the licence of IBM.
 *
 * @author Luc Girardin
 */
class Db2Vendor : JdbcVendor {
    override val id = "db2"
    override val title = "IBM Db2"
    override val family = "db2"
    override val driverClass = "com.ibm.db2.jcc.DB2Driver"
    override val driverDownload = "db2"
    override val urlPrefixes = listOf("jdbc:db2:")
    override val productNames = listOf("db2")
    override val defaultPort = 50000
    // -4214: the connection authorization failed
    override val loginErrorCodes = setOf(-4214)
    override val dialect: SqlDialect = Db2Dialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: "jdbc:db2://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"
}

/**
 * The SQL of IBM Db2.
 *
 * @author Luc Girardin
 */
object Db2Dialect : SqlDialect("db2") {
    override val systemSchemas: Set<String> = setOf(
        "sysibm", "syscat", "sysfun", "sysproc", "sysstat", "systools", "sysibmadm", "syspublic", "nullid", "sqlj",
        "sysibminternal", "sysibmts",
    )

    override fun textLength(expression: String): String = "LENGTH($expression)"

    override fun binaryLength(expression: String): String = "LENGTH($expression)"
}
