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
 * HSQLDB: a database file (its .script, opened read-only, never created) or a database of a server; downloaded.
 *
 * @author Luc Girardin
 */
class HsqldbVendor : JdbcVendor {
    override val id = "hsqldb"
    override val title = "HSQLDB"
    override val family = "embedded"
    override val driverClass = "org.hsqldb.jdbc.JDBCDriver"
    override val driverDownload = "hsqldb"
    override val urlPrefixes = listOf("jdbc:hsqldb:")
    override val productNames = listOf("hsql database engine", "hsqldb")
    override val kind = VendorKind.ServerOrFile
    override val defaultPort = 9001
    override val fileExtensions = listOf("script")
    override val dialect: SqlDialect = HsqldbDialect

    override fun url(settings: ConnectionSettings): String {
        settings.url?.takeIf { it.isNotBlank() }?.let { return it }
        settings.file?.takeIf { it.isNotBlank() }?.let { file ->
            return "jdbc:hsqldb:file:" + File(file).absolutePath.removeSuffix(".script").removeSuffix(".properties") + ";readonly=true;ifexists=true"
        }
        return "jdbc:hsqldb:hsql://${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"
    }
}

/**
 * The SQL of HSQLDB.
 *
 * @author Luc Girardin
 */
object HsqldbDialect : SqlDialect("hsqldb") {
    override val systemSchemas: Set<String> = setOf("information_schema", "system_lobs")
}

/**
 * Apache Derby: a database (a folder) opened by the embedded driver, never created; downloaded.
 *
 * @author Luc Girardin
 */
class DerbyVendor : JdbcVendor {
    override val id = "derby"
    override val title = "Apache Derby"
    override val family = "embedded"
    override val driverClass = "org.apache.derby.iapi.jdbc.AutoloadedDriver"
    override val driverDownload = "derby"
    override val urlPrefixes = listOf("jdbc:derby:")
    override val productNames = listOf("apache derby")
    override val kind = VendorKind.File
    override val dialect: SqlDialect = DerbyDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: ("jdbc:derby:" + File(settings.file ?: settings.database).absolutePath)
}

/**
 * The SQL of Apache Derby.
 *
 * @author Luc Girardin
 */
object DerbyDialect : SqlDialect("derby") {
    override fun isSystem(schema: String?, name: String): Boolean = schema?.uppercase()?.let { it.startsWith("SYS") || it == "NULLID" || it == "SQLJ" } == true

    override fun textLength(expression: String): String = "LENGTH($expression)"

    override fun binaryLength(expression: String): String = "LENGTH($expression)"
}
