/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import java.sql.ResultSetMetaData
import java.sql.SQLException

/**
 * How a database is reached: through a server (host, port, database), as a file, or either (H2).
 *
 * @author Luc Girardin
 */
enum class VendorKind { Server, File, ServerOrFile }

/**
 * Where a database is, as the fields of the dialogs give it: [vendor] is the [JdbcVendor.id]. A [url] typed by the
 * user wins over the fields. Never a password: it is given apart ([Login]), so that settings can be kept.
 *
 * @author Luc Girardin
 */
data class ConnectionSettings(
    val vendor: String,
    val host: String = "",
    val port: Int? = null,
    val database: String = "",
    val file: String? = null,
    val url: String? = null,
    val properties: Map<String, String> = emptyMap(),
    /** The SSH tunnel the database is reached through, null for none. */
    val ssh: SshSettings? = null,
    /** The class of the driver of an "Other database" ([OtherVendor]), whose files the user added. */
    val driverClass: String? = null,
    /** How the connection is encrypted, null for the default of the driver. */
    val ssl: SslSettings? = null,
)

/**
 * The encryption of a connection: its [mode], and the certificate of the authority to check the server against.
 *
 * @author Luc Girardin
 */
data class SslSettings(val mode: SslMode, val caFile: String? = null)

/**
 * How a connection is encrypted: not at all, without checking who the server is, or with its certificate checked.
 *
 * @author Luc Girardin
 */
enum class SslMode {
    /** Not encrypted. */
    Disabled,

    /** Encrypted, the certificate of the server not checked. */
    Required,

    /** Encrypted, the certificate and the name of the server checked. */
    Verified,
}

/**
 * A JDBC driver of a vendor: its class, the driver of the manifests it is downloaded as ([JdbcDrivers]) when it is not
 * on the class path, and how the URLs of the vendor are given to it.
 *
 * @author Luc Girardin
 */
class DriverRef(val className: String, val download: String? = null, val rewrite: (String) -> String = { it })

/**
 * An SSH host the database is reached through ([JdbcTunnels]): [host] may be an alias of `~/.ssh/config`, whose
 * HostName, User, Port, IdentityFile, ProxyJump and IdentityAgent then apply. [jump] is a jump host
 * (`user@host:port`, several separated by commas), when not that of the configuration. No password nor passphrase:
 * they are given apart ([SshSecrets]).
 *
 * @author Luc Girardin
 */
data class SshSettings(
    val host: String,
    val port: Int? = null,
    val user: String = "",
    val keyFile: String? = null,
    val useAgent: Boolean = true,
    val jump: String? = null,
)

/**
 * A user name and its password.
 *
 * @author Luc Girardin
 */
class Login(val user: String, val password: String) {
    override fun toString(): String = "Login($user)"
}

/**
 * A database product, or a family of products sharing a driver: what differs between them in reaching and reading
 * them. Found by [JdbcVendors] among the vendor modules (`molap-jdbc-<family>`) on the class path, each declaring its
 * vendors as services of this interface.
 *
 * @author Luc Girardin
 */
interface JdbcVendor {
    /** Stable identifier, kept in the settings: "postgresql", "mysql", "sqlserver", "sqlite", "h2", … */
    val id: String

    /** The name shown to the user. */
    val title: String

    /** The vendors of one family are grouped in the dialogs; usually the module's name. */
    val family: String get() = id

    /** The class of the JDBC driver. */
    val driverClass: String

    /** The id of the driver of the manifests that is downloaded for this vendor, null when it is bundled. */
    val driverDownload: String? get() = null

    /** The drivers of this vendor in the order of preference: the first available is used ([JdbcDrivers.driver]). */
    val drivers: List<DriverRef> get() = listOf(DriverRef(driverClass, driverDownload) { driverUrl(it) })

    /** The beginnings of the JDBC URLs of this vendor ("jdbc:postgresql:"), by which a URL finds its vendor. */
    val urlPrefixes: List<String>

    /**
     * Lower-case fragments of [java.sql.DatabaseMetaData.getDatabaseProductName] identifying the product, by which a
     * connection opened elsewhere finds its vendor.
     */
    val productNames: List<String>

    /** How the database is reached. */
    val kind: VendorKind get() = VendorKind.Server

    /** The port of the servers, null for files. */
    val defaultPort: Int? get() = null

    /** Whether the connection names a host (not BigQuery: a project of Google Cloud, as the database). */
    val needsHost: Boolean get() = true

    /** The extensions of the database files, without the dot. */
    val fileExtensions: List<String> get() = emptyList()

    /** The error codes ([SQLException.getErrorCode]) by which the database refuses a user name or password. */
    val loginErrorCodes: Set<Int> get() = emptySet()

    /** The SQL of the database. */
    val dialect: SqlDialect

    /** The JDBC URL of [settings] (their [ConnectionSettings.url] when one was typed). */
    fun url(settings: ConnectionSettings): String

    /** The URL given to the driver for the URL [url] of this vendor (MySQL's, read by the driver of MariaDB). */
    fun driverUrl(url: String): String = url

    /**
     * [url] with its host and port replaced by those of the local end of a tunnel ([localPort] on 127.0.0.1) to
     * [host]; the vendors whose drivers check the name of the server in its certificate keep [host] for that.
     */
    fun tunneledUrl(url: String, host: String, localPort: Int): String = JdbcUrls.withEndpoint(url, "127.0.0.1", localPort)

    /** The properties of every connection, under those given (SQLite's read-only mode). */
    fun connectionProperties(): Map<String, String> = emptyMap()

    /** The properties of the driver for [ssl]; none for a vendor that has no options of encryption. */
    fun sslProperties(ssl: SslSettings): Map<String, String> = emptyMap()

    /** The properties of the connections to [url] ([connectionProperties] by default). */
    fun connectionProperties(url: String): Map<String, String> = connectionProperties()

    /** How the column [column] of a result is read: its class, and its values. */
    fun reader(metaData: ResultSetMetaData, column: Int): ColumnReader = ColumnReaders.of(metaData, column)

    /** Whether [e] is the database refusing a user name or password (or asking for them). */
    fun isLoginError(e: SQLException): Boolean = JdbcConnections.isLoginError(e, loginErrorCodes)

    /**
     * The documentation of the tables (column null) and columns, by schema, table and column, where the driver does
     * not give it as remarks (the MS_Description properties of SQL Server).
     */
    fun descriptions(connection: java.sql.Connection): Map<Triple<String, String, String?>, String> = emptyMap()

    /** Whether the JDBC [url] is one of this vendor. */
    fun accepts(url: String): Boolean = urlPrefixes.any { url.startsWith(it, ignoreCase = true) }
}

/** The host of a URL, bracketed when an IPv6 address. */
fun urlHost(host: String): String = if (':' in host && !host.startsWith("[")) "[$host]" else host

/** Whether [host] is this computer. */
fun isLocalHost(host: String): Boolean = host.trim().lowercase() in setOf("localhost", "127.0.0.1", "::1", "[::1]")

/**
 * A database without a vendor module: its JDBC URL typed, its driver (class and files) given by the user
 * ([ConnectionSettings.driverClass], [JdbcDrivers.addFiles]). Always known, as `other`.
 *
 * @author Luc Girardin
 */
class OtherVendor : JdbcVendor {
    override val id = ID
    override val title = "Other database"
    override val family = "other"
    override val driverClass = ""
    override val urlPrefixes: List<String> = emptyList()
    override val productNames: List<String> = emptyList()
    override val dialect: SqlDialect = SqlDialect.Default
    override val drivers: List<DriverRef> = emptyList()

    override fun url(settings: ConnectionSettings): String = settings.url.orEmpty()

    companion object {
        /** The [JdbcVendor.id] of the databases that are given by their URL and driver. */
        const val ID = "other"
    }
}
