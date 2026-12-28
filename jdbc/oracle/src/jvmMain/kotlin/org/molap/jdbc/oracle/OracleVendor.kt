/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.oracle

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.urlHost

/**
 * Oracle Database, its service named as the database; the driver downloaded (Oracle Free Use Terms).
 *
 * @author Luc Girardin
 */
class OracleVendor : JdbcVendor {
    override val id = "oracle"
    override val title = "Oracle"
    override val family = "oracle"
    override val driverClass = "oracle.jdbc.OracleDriver"
    override val driverDownload = "oracle"
    override val urlPrefixes = listOf("jdbc:oracle:")
    override val productNames = listOf("oracle")
    override val defaultPort = 1521
    // ORA-01017: invalid username/password; ORA-28000: the account is locked
    override val loginErrorCodes = setOf(1017, 28000)
    override val dialect: SqlDialect = OracleDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: "jdbc:oracle:thin:@//${urlHost(settings.host.trim())}:${settings.port ?: defaultPort}/${settings.database.trim()}"
}

/**
 * The SQL of Oracle Database.
 *
 * @author Luc Girardin
 */
object OracleDialect : SqlDialect("oracle") {
    override val systemSchemas: Set<String> = setOf(
        "sys", "system", "outln", "dbsnmp", "xdb", "mdsys", "ctxsys", "ordsys", "orddata", "ordplugins", "wmsys", "lbacsys",
        "olapsys", "audsys", "gsmadmin_internal", "gsmcatuser", "gsmuser", "ojvmsys", "dvsys", "dvf", "appqossys", "dbsfwuser",
        "remote_scheduler_agent", "ggsys", "anonymous", "si_informtn_schema", "mddata", "sysbackup", "sysdg", "syskm", "sysrac",
        "dip", "oracle_ocm", "xs\$null", "dgpdb_int", "pdbadmin", "sys\$umf", "lbac_triggers",
    )

    override fun isSystem(schema: String?, name: String): Boolean =
        super.isSystem(schema, name) || schema?.lowercase()?.startsWith("apex_") == true || name.startsWith("BIN$")

    override fun textLength(expression: String): String = "LENGTH($expression)"

    override fun binaryLength(expression: String): String = "DBMS_LOB.GETLENGTH($expression)"
}
