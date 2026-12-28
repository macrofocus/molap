/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.embedded

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.VendorKind
import org.molap.jdbc.urlHost
import java.io.File

/**
 * H2: a database file (never created when missing), or a database of an H2 server.
 *
 * @author Luc Girardin
 */
class H2Vendor : JdbcVendor {
    override val id = "h2"
    override val title = "H2"
    override val family = "embedded"
    override val driverClass = "org.h2.Driver"
    override val urlPrefixes = listOf("jdbc:h2:")
    override val productNames = listOf("h2")
    override val kind = VendorKind.ServerOrFile
    override val defaultPort = 9092
    override val fileExtensions = listOf("mv.db")
    override val dialect: SqlDialect = H2Dialect

    override fun url(settings: ConnectionSettings): String {
        settings.url?.takeIf { it.isNotBlank() }?.let { return it }
        settings.file?.takeIf { it.isNotBlank() }?.let { file ->
            return "jdbc:h2:file:" + File(file).absolutePath.removeSuffix(".mv.db") + ";IFEXISTS=TRUE"
        }
        return "jdbc:h2:tcp://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"
    }
}

/**
 * The SQL of H2.
 *
 * @author Luc Girardin
 */
object H2Dialect : SqlDialect("h2") {
    override val systemSchemas: Set<String> = setOf("information_schema")
}
