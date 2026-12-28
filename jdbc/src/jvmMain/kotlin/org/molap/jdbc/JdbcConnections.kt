/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.Driver
import java.sql.DriverManager
import java.sql.SQLException
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * A connection with the vendor of its database (null for a database no vendor module knows) and its dialect; what it
 * holds open besides ([resources]: its tunnel) is closed with it.
 *
 * @author Luc Girardin
 */
class DatabaseConnection(
    val connection: Connection,
    val vendor: JdbcVendor?,
    val dialect: SqlDialect,
    private val resources: List<AutoCloseable> = emptyList(),
) : AutoCloseable {
    override fun close() {
        val _ = runCatching { connection.close() }
        for (resource in resources) {
            val _ = runCatching { resource.close() }
        }
    }

    /** This connection, closing [resource] too. */
    fun holding(resource: AutoCloseable): DatabaseConnection = DatabaseConnection(connection, vendor, dialect, resources + resource)

    /**
     * The JDBC connection, closing all of this when it is closed (its tunnel too): for the code that keeps a
     * [Connection] alone.
     */
    fun closingAll(): Connection {
        if (resources.isEmpty()) return connection
        val handler = InvocationHandler { _, method, arguments ->
            if (method.name == "close" && arguments.isNullOrEmpty()) {
                close()
                null
            } else {
                try {
                    method.invoke(connection, *(arguments ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.targetException
                }
            }
        }
        return Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java), handler) as Connection
    }

    companion object {
        /** [connection], opened elsewhere, with its vendor found by the product name of its database. */
        fun of(connection: Connection): DatabaseConnection {
            val vendor = JdbcVendors.forProduct(runCatching { connection.metaData.databaseProductName }.getOrNull())
            return DatabaseConnection(connection, vendor, vendor?.dialect ?: SqlDialect.Default)
        }
    }
}

/**
 * What [JdbcConnections.connect] asks when the database wants a user name and password.
 *
 * @author Luc Girardin
 */
class LoginRequest(val url: String, val vendor: JdbcVendor?, val previous: Login?, val error: SQLException)

/**
 * Opens connections, read-only, asking for the user name and password when the database refuses them.
 *
 * @author Luc Girardin
 */
object JdbcConnections {
    /** The JDBC URL of [settings]: the one typed, or the vendor's from the fields. */
    fun url(settings: ConnectionSettings): String {
        settings.url?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val vendor = JdbcVendors[settings.vendor] ?: throw IllegalArgumentException("Unknown database vendor: ${settings.vendor}")
        return vendor.url(settings)
    }

    /**
     * Connects to [url] with [login] and [properties], read-only where the driver can: with the driver of its vendor
     * (bundled, downloaded or added by the user, [JdbcDrivers]), with the driver of the class [driverClass] (an Other
     * database), or with the drivers registered with [DriverManager] for a URL of no vendor.
     */
    fun connect(url: String, login: Login? = null, properties: Map<String, String> = emptyMap(), driverClass: String? = null): DatabaseConnection {
        val vendor = if (driverClass.isNullOrBlank()) JdbcVendors.forUrl(url) else null
        val info = Properties()
        vendor?.let { info.putAll(it.connectionProperties(url)) }
        info.putAll(properties)
        login?.let {
            info["user"] = it.user
            info["password"] = it.password
        }
        val connection = when {
            !driverClass.isNullOrBlank() -> {
                val driver = JdbcDrivers.forClass(driverClass)
                JdbcDrivers.withLoaderOf(driver) { driver.connect(url, info) }
                    ?: throw SQLException("The driver $driverClass does not accept $url", "08001")
            }
            vendor != null -> {
                val (driver, ref) = JdbcDrivers.driver(vendor)
                JdbcDrivers.withLoaderOf(driver) { driver.connect(ref.rewrite(url), info) }
                    ?: throw SQLException("The driver of ${vendor.title} does not accept $url", "08001")
            }
            else -> DriverManager.getConnection(url, info)
        }
        val _ = runCatching { connection.isReadOnly = true }
        return if (vendor != null) DatabaseConnection(connection, vendor, vendor.dialect) else DatabaseConnection.of(connection)
    }

    /**
     * Connects to [url] with [login]; when the database refuses it (or asks for one), asks [ask] and tries again until
     * it works.
     *
     * @throws CancellationException when [ask] gives null
     */
    fun connect(url: String, login: Login?, properties: Map<String, String> = emptyMap(), driverClass: String? = null, ask: (LoginRequest) -> Login?): DatabaseConnection {
        var current = login
        while (true) {
            try {
                return connect(url, current, properties, driverClass)
            } catch (e: SQLException) {
                val vendor = JdbcVendors.forUrl(url)
                if (!(vendor?.isLoginError(e) ?: isLoginError(e))) throw e
                current = ask(LoginRequest(url, vendor, current, e)) ?: throw CancellationException(e.message)
            }
        }
    }

    /**
     * Connects to the database of [settings] (through its SSH tunnel, if it has one, opened with [ssh] and the
     * [JdbcTunnels.prompts]) with [login]; when the database refuses it, asks [ask] as [connect] by URL does, or
     * throws its refusal without [ask].
     */
    fun connect(settings: ConnectionSettings, login: Login?, ssh: SshSecrets? = null, ask: ((LoginRequest) -> Login?)? = null): DatabaseConnection {
        val url = url(settings)
        val driverClass = settings.driverClass.takeIf { settings.vendor == OtherVendor.ID }
        // The encryption, under the properties the user gave
        val properties = (settings.ssl?.let { ssl -> JdbcVendors[settings.vendor]?.sslProperties(ssl) }.orEmpty()) + settings.properties
        fun connectTo(target: String) =
            if (ask != null) connect(target, login, properties, driverClass, ask) else connect(target, login, properties, driverClass)
        val tunnelSettings = settings.ssh ?: return connectTo(url)
        val (tunnel, local) = JdbcTunnels.open(url, JdbcVendors.forUrl(url) ?: JdbcVendors[settings.vendor], tunnelSettings, ssh)
        return try {
            connectTo(local).holding(tunnel)
        } catch (e: Throwable) {
            tunnel.close()
            throw e
        }
    }

    /**
     * Whether [e] (or one of its causes) is a database refusing a user name or password: SQLState 28 (invalid
     * authorization), [codes] of the vendor, or a refused connection naming the password.
     */
    fun isLoginError(e: SQLException, codes: Set<Int> = emptySet()): Boolean =
        generateSequence<Throwable>(e) { it.cause }.filterIsInstance<SQLException>().any {
            val state = it.sqlState.orEmpty()
            state.startsWith("28") || it.errorCode in codes ||
                state == "08004" && it.message?.contains("password", ignoreCase = true) == true
        }
}
