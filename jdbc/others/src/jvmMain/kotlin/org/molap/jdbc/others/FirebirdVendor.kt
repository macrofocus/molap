/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.others

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.urlHost

/**
 * Firebird: the database as its path or alias on the server; Jaybird downloaded.
 *
 * @author Luc Girardin
 */
class FirebirdVendor : JdbcVendor {
    override val id = "firebird"
    override val title = "Firebird"
    override val family = "others"
    override val driverClass = "org.firebirdsql.jdbc.FBDriver"
    override val driverDownload = "firebird"
    override val urlPrefixes = listOf("jdbc:firebird:", "jdbc:firebirdsql:")
    override val productNames = listOf("firebird")
    override val defaultPort = 3050
    // isc_login
    override val loginErrorCodes = setOf(335544472)
    override val dialect: SqlDialect = FirebirdDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: "jdbc:firebird://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"
}

/**
 * The SQL of Firebird, which has no schemas: the tables of the system are known by their names.
 *
 * @author Luc Girardin
 */
object FirebirdDialect : SqlDialect("firebird") {
    override val systemSchemas: Set<String> = emptySet()

    override fun isSystem(schema: String?, name: String): Boolean = name.startsWith("RDB$") || name.startsWith("MON$") || name.startsWith("SEC$")
}
