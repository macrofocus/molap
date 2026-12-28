/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import java.io.File
import java.sql.SQLException
import java.util.ServiceLoader

/**
 * The password and the passphrase of the key of an SSH connection, typed by the user; never saved.
 *
 * @author Luc Girardin
 */
class SshSecrets(val password: String? = null, val passphrase: String? = null) {
    override fun toString(): String = "SshSecrets"
}

/**
 * The local end of a tunnel to a database, on 127.0.0.1; closing it closes the tunnel.
 *
 * @author Luc Girardin
 */
interface Tunnel : AutoCloseable {
    /** The port of the tunnel on this computer. */
    val localPort: Int
}

/**
 * Opens tunnels: the module molap-jdbc-ssh, a service of this interface.
 *
 * @author Luc Girardin
 */
interface TunnelProvider {
    /**
     * A tunnel through [ssh] to [targetHost]:[targetPort] (as the SSH host sees it), asking [prompts] what it needs.
     *
     * @throws TunnelException when it cannot be opened
     * @throws kotlin.coroutines.cancellation.CancellationException when the user cancels a question
     */
    fun open(ssh: SshSettings, secrets: SshSecrets?, targetHost: String, targetPort: Int, prompts: TunnelPrompts): Tunnel
}

/**
 * An SSH tunnel that could not be opened, with the reason for the user.
 *
 * @author Luc Girardin
 */
class TunnelException(message: String, cause: Throwable? = null) : SQLException(message, "08001", cause)

/**
 * What an SSH connection asks the user; each answer null (or false) when the user cancels or refuses.
 *
 * @author Luc Girardin
 */
interface TunnelPrompts {
    /** The password of [destination] (`user@host`), [failed] when the previous one was refused. */
    fun password(destination: String, failed: Boolean): String?

    /** The passphrase of the private key [file]. */
    fun passphrase(file: String): String?

    /** The answers to the questions of [destination] (a code of a second factor): [prompts] with whether to show the answer. */
    fun keyboardInteractive(destination: String, name: String, instruction: String, prompts: List<Pair<String, Boolean>>): List<String>?

    /** Whether to trust the key of an unknown host, by its [fingerprint] (`SHA256:…`). */
    fun acceptHostKey(host: String, port: Int, keyType: String, fingerprint: String): Boolean

    /** Tells that the key of a known host changed (the connection is refused). */
    fun hostKeyChanged(host: String, port: Int, keyType: String, fingerprint: String)

    /** Answers nothing: no password, no unknown host trusted. */
    object None : TunnelPrompts {
        override fun password(destination: String, failed: Boolean): String? = null
        override fun passphrase(file: String): String? = null
        override fun keyboardInteractive(destination: String, name: String, instruction: String, prompts: List<Pair<String, Boolean>>): List<String>? = null
        override fun acceptHostKey(host: String, port: Int, keyType: String, fingerprint: String): Boolean = false
        override fun hostKeyChanged(host: String, port: Int, keyType: String, fingerprint: String) {}
    }
}

/**
 * The tunnels of the connections: the provider on the class path, and who answers its questions.
 *
 * @author Luc Girardin
 */
object JdbcTunnels {
    /** Who answers the questions of the SSH connections: the dialogs of the applications ([TunnelPrompts.None] by default). */
    @Volatile
    var prompts: TunnelPrompts = TunnelPrompts.None

    /** What opens the tunnels, null without the module molap-jdbc-ssh. */
    val provider: TunnelProvider? by lazy {
        ServiceLoader.load(TunnelProvider::class.java, TunnelProvider::class.java.classLoader).firstOrNull()
    }

    /**
     * A tunnel through [ssh] to where [url] points (its host and port, the default port of [vendor] when it names
     * none), and the URL through it.
     */
    fun open(url: String, vendor: JdbcVendor?, ssh: SshSettings, secrets: SshSecrets?, prompts: TunnelPrompts = this.prompts): Pair<Tunnel, String> {
        val provider = provider ?: throw TunnelException("SSH tunnels are not available (molap-jdbc-ssh is missing)")
        val (host, port) = JdbcUrls.endpoint(url)
            ?: throw TunnelException("The URL $url does not name a host to reach through SSH")
        val target = port ?: vendor?.defaultPort ?: throw TunnelException("The URL $url does not name a port")
        val tunnel = provider.open(ssh, secrets, host, target, prompts)
        val local = try {
            vendor?.tunneledUrl(url, host, tunnel.localPort) ?: JdbcUrls.withEndpoint(url, "127.0.0.1", tunnel.localPort)
        } catch (e: RuntimeException) {
            tunnel.close()
            throw e
        }
        return tunnel to local
    }
}

/**
 * The host and port of the JDBC URLs of the form `jdbc:<vendor>[:<sub>]://host[:port]…`.
 *
 * @author Luc Girardin
 */
object JdbcUrls {
    private val ENDPOINT = Regex("""^(jdbc:[^/]*//)(\[[^\]]+]|[^:/;?,\\]+)(?::(\d+))?""", RegexOption.IGNORE_CASE)

    /** The host (without the brackets of an IPv6 address) and port (null when not given) of [url]; null when it names none. */
    fun endpoint(url: String): Pair<String, Int?>? {
        val match = ENDPOINT.find(url) ?: return null
        val host = match.groupValues[2].removePrefix("[").removeSuffix("]")
        return host to match.groupValues[3].takeIf { it.isNotEmpty() }?.toInt()
    }

    /** [url] with its host and port replaced. */
    fun withEndpoint(url: String, host: String, port: Int): String {
        val match = ENDPOINT.find(url) ?: throw IllegalArgumentException("No host in $url")
        return match.groupValues[1] + urlHost(host) + ":" + port + url.substring(match.range.last + 1)
    }
}

/**
 * The folder of the data of the Macrofocus applications shared by them (the hosts trusted by SSH, the drivers
 * downloaded): `~/Library/Application Support/Macrofocus` on macOS, `%LOCALAPPDATA%\Macrofocus` on Windows,
 * `$XDG_DATA_HOME/macrofocus` (`~/.local/share/macrofocus`) elsewhere. The system property `macrofocus.data` replaces it.
 *
 * @author Luc Girardin
 */
object UserData {
    /** The folder, which may not exist yet. */
    val directory: File
        get() {
            System.getProperty("macrofocus.data")?.takeIf { it.isNotBlank() }?.let { return File(it) }
            val home = System.getProperty("user.home")
            val os = System.getProperty("os.name").lowercase()
            return when {
                "mac" in os -> File(home, "Library/Application Support/Macrofocus")
                "win" in os -> File(System.getenv("LOCALAPPDATA") ?: "$home\\AppData\\Local", "Macrofocus")
                else -> File(System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share", "macrofocus")
            }
        }
}
