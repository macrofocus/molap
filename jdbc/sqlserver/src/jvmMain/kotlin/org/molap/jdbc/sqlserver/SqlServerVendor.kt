/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.sqlserver

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcUrls
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.SslMode
import org.molap.jdbc.SslSettings
import org.molap.jdbc.isLocalHost
import java.sql.Connection

/**
 * Microsoft SQL Server and Azure SQL.
 *
 * @author Luc Girardin
 */
class SqlServerVendor : JdbcVendor {
    override val id = "sqlserver"
    override val title = "Microsoft SQL Server"
    override val family = "sqlserver"
    override val driverClass = "com.microsoft.sqlserver.jdbc.SQLServerDriver"
    override val urlPrefixes = listOf("jdbc:sqlserver:")
    override val productNames = listOf("microsoft sql server", "sql server")
    override val defaultPort = 1433
    override val loginErrorCodes = setOf(LOGIN_FAILED)
    override val dialect: SqlDialect = SqlServerDialect

    /** The servers of development (on this computer) have certificates of their own, trusted. */
    override fun url(settings: ConnectionSettings): String {
        settings.url?.takeIf { it.isNotBlank() }?.let { return it }
        val host = settings.host.trim()
        return "jdbc:sqlserver://$host:${settings.port ?: defaultPort};databaseName=${settings.database.trim()}" +
            if (isLocalHost(host)) ";trustServerCertificate=true" else ""
    }

    override fun sslProperties(ssl: SslSettings): Map<String, String> = sqlServerSsl(ssl)

    /** Through a tunnel, the certificate of the server is still checked against its own name. */
    override fun tunneledUrl(url: String, host: String, localPort: Int): String {
        val local = JdbcUrls.withEndpoint(url, "127.0.0.1", localPort)
        return if ("hostnameincertificate" in local.lowercase()) local else local.trimEnd(';') + ";hostNameInCertificate=" + host
    }

    /** The MS_Description properties of the tables and columns. */
    override fun descriptions(connection: Connection): Map<Triple<String, String, String?>, String> {
        val descriptions = HashMap<Triple<String, String, String?>, String>()
        connection.createStatement().use { statement ->
            statement.executeQuery(
                """
                SELECT s.name, t.name, c.name, CAST(p.value AS NVARCHAR(4000))
                FROM sys.extended_properties p
                JOIN sys.tables t ON t.object_id = p.major_id
                JOIN sys.schemas s ON s.schema_id = t.schema_id
                LEFT JOIN sys.columns c ON c.object_id = p.major_id AND c.column_id = p.minor_id
                WHERE p.class = 1 AND p.name = 'MS_Description'
                """.trimIndent()
            ).use { rs ->
                while (rs.next()) {
                    val text = rs.getString(4)?.takeIf { it.isNotBlank() } ?: continue
                    descriptions[Triple(rs.getString(1), rs.getString(2), rs.getString(3))] = text
                }
            }
        }
        return descriptions
    }

    private companion object {
        const val LOGIN_FAILED = 18456
    }
}

/**
 * The SQL of Microsoft SQL Server.
 *
 * @author Luc Girardin
 */
object SqlServerDialect : SqlDialect("sqlserver") {
    // Closing a result early reads its remaining rows
    override val cancelsToStop: Boolean get() = true
    override val systemSchemas: Set<String> = setOf("information_schema", "sys")

    override fun count(argument: String): String = "COUNT_BIG($argument)"

    // AVG of integers is an integer
    override fun mean(expression: String): String = "AVG(CAST($expression AS FLOAT))"

    override fun textLength(expression: String): String = "LEN($expression)"

    override fun binaryLength(expression: String): String = "DATALENGTH($expression)"
}

/**
 * Azure SQL Database and Azure Synapse Analytics: SQL Server, its driver, encrypted (`<server>.database.windows.net`).
 *
 * @author Luc Girardin
 */
class AzureSqlVendor(override val id: String = "azure-sql", override val title: String = "Azure SQL Database") : JdbcVendor {
    override val family = "sqlserver"
    override val driverClass = "com.microsoft.sqlserver.jdbc.SQLServerDriver"
    override val urlPrefixes: List<String> = emptyList()
    override val productNames: List<String> = emptyList()
    override val defaultPort = 1433
    override val loginErrorCodes = setOf(18456)
    override val dialect: SqlDialect = SqlServerDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() }
            ?: "jdbc:sqlserver://${settings.host.trim()}:${settings.port ?: defaultPort};databaseName=${settings.database.trim()};encrypt=true;loginTimeout=30"

    override fun descriptions(connection: Connection) = SqlServerVendor().descriptions(connection)

    override fun sslProperties(ssl: SslSettings): Map<String, String> = sqlServerSsl(ssl)
}

/**
 * Azure Synapse Analytics (a vendor of its own for the dialogs).
 *
 * @author Luc Girardin
 */
class AzureSynapseVendor : JdbcVendor by AzureSqlVendor("azure-synapse", "Azure Synapse Analytics")

/**
 * Sybase ASE, through jTDS (LGPL, downloaded).
 *
 * @author Luc Girardin
 */
class SybaseVendor : JdbcVendor {
    override val id = "sybase"
    override val title = "Sybase ASE"
    override val family = "sqlserver"
    override val driverClass = "net.sourceforge.jtds.jdbc.Driver"
    override val driverDownload = "jtds"
    override val urlPrefixes = listOf("jdbc:jtds:sybase:")
    override val productNames = listOf("adaptive server enterprise", "sybase")
    override val defaultPort = 5000
    override val dialect: SqlDialect = SqlDialect.Default

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: "jdbc:jtds:sybase://${settings.host.trim()}:${settings.port ?: defaultPort}/${settings.database.trim()}"
}

/** The encryption of the driver of SQL Server (which checks the certificate against the trust store of the JDK). */
internal fun sqlServerSsl(ssl: SslSettings): Map<String, String> = when (ssl.mode) {
    SslMode.Disabled -> mapOf("encrypt" to "false")
    SslMode.Required -> mapOf("encrypt" to "true", "trustServerCertificate" to "true")
    SslMode.Verified -> mapOf("encrypt" to "true", "trustServerCertificate" to "false")
}
