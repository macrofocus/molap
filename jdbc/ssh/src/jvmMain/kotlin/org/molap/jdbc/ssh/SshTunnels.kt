/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.ssh

import org.apache.sshd.agent.SshAgent
import org.apache.sshd.agent.SshAgentFactory
import org.apache.sshd.agent.SshAgentServer
import org.apache.sshd.client.SshClient
import org.apache.sshd.client.auth.keyboard.UserInteraction
import org.apache.sshd.client.auth.password.PasswordIdentityProvider
import org.apache.sshd.client.config.hosts.ConfigFileHostEntryResolver
import org.apache.sshd.client.config.hosts.HostConfigEntry
import org.apache.sshd.client.config.hosts.HostConfigEntryResolver
import org.apache.sshd.client.config.hosts.KnownHostEntry
import org.apache.sshd.client.keyverifier.ServerKeyVerifier
import org.apache.sshd.client.session.ClientSession
import org.apache.sshd.common.AttributeRepository
import org.apache.sshd.common.FactoryManager
import org.apache.sshd.common.NamedResource
import org.apache.sshd.common.channel.ChannelFactory
import org.apache.sshd.common.config.keys.FilePasswordProvider
import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.common.config.keys.PublicKeyEntryResolver
import org.apache.sshd.common.keyprovider.KeyIdentityProvider
import org.apache.sshd.common.session.ConnectionService
import org.apache.sshd.common.session.Session
import org.apache.sshd.common.session.SessionContext
import org.apache.sshd.common.util.net.SshdSocketAddress
import org.apache.sshd.common.util.security.SecurityUtils
import org.apache.sshd.core.CoreModuleProperties
import org.molap.jdbc.JdbcTunnels
import org.molap.jdbc.SshSecrets
import org.molap.jdbc.SshSettings
import org.molap.jdbc.Tunnel
import org.molap.jdbc.TunnelException
import org.molap.jdbc.TunnelPrompts
import org.molap.jdbc.TunnelProvider
import org.molap.jdbc.UserData
import java.io.IOException
import java.net.SocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.security.KeyPair
import java.security.PublicKey
import java.time.Duration
import kotlin.coroutines.cancellation.CancellationException

/**
 * The tunnels of molap-jdbc through SSH ([SshTunnels]), as the [TunnelProvider] of the class path.
 *
 * @author Luc Girardin
 */
class SshTunnelProvider : TunnelProvider {
    override fun open(ssh: SshSettings, secrets: SshSecrets?, targetHost: String, targetPort: Int, prompts: TunnelPrompts): Tunnel =
        SshTunnels.open(ssh, secrets, targetHost, targetPort, prompts)
}

/**
 * SSH tunnels with Apache MINA SSHD, as OpenSSH would make them: the hosts of `~/.ssh/config` (HostName, User, Port,
 * IdentityFile, ProxyJump, IdentityAgent), the keys of the agent, of the key file given and the default ones
 * (`~/.ssh/id_ed25519`, `id_ecdsa`, `id_rsa`), the password, the questions of a second factor; the keys of the hosts
 * checked against `~/.ssh/known_hosts` and those the user trusted, kept in [knownHosts] (never in the file of OpenSSH).
 *
 * A session per SSH host and user, shared by the connections through it and closed with the last; a local forward per
 * connection, on 127.0.0.1 and a port of the system. The same sessions run commands on the hosts ([session]: a
 * scan of a remote folder, for example).
 *
 * @author Luc Girardin
 */
object SshTunnels {
    private val home: Path get() = Paths.get(System.getProperty("user.home"))

    /** The configuration of OpenSSH; null for none. */
    @Volatile
    var configFile: Path? = home.resolve(".ssh/config")

    /** The hosts known to OpenSSH, read only. */
    @Volatile
    var userKnownHosts: Path = home.resolve(".ssh/known_hosts")

    /** The hosts the user trusted from the applications. */
    @Volatile
    var knownHosts: Path = UserData.directory.toPath().resolve("known_hosts")

    /** The keys tried when none is given. */
    @Volatile
    var defaultKeys: List<Path> = listOf("id_ed25519", "id_ecdsa", "id_rsa").map { home.resolve(".ssh/$it") }

    /** Where the SSH agent listens, when the configuration names none (IdentityAgent). */
    @Volatile
    var agent: () -> String? = { SshAgents.defaultAddress() }

    /** How long to wait for the connection, and for the sign-in. */
    var timeout: Duration = Duration.ofSeconds(30)

    private class Shared(val session: ClientSession, var count: Int)

    private val sessions = HashMap<String, Shared>()
    private var client: SshClient? = null

    /** A tunnel through [ssh] to [targetHost]:[targetPort]; see [TunnelProvider.open]. */
    fun open(ssh: SshSettings, secrets: SshSecrets?, targetHost: String, targetPort: Int, prompts: TunnelPrompts): Tunnel {
        val (key, shared) = acquire(ssh, secrets, prompts)
        try {
            val tracker = shared.session.createLocalPortForwardingTracker(SshdSocketAddress("127.0.0.1", 0), SshdSocketAddress(targetHost, targetPort))
            return object : Tunnel {
                override val localPort: Int = tracker.boundAddress.port

                override fun close() {
                    val _ = runCatching { tracker.close() }
                    release(key, shared)
                }
            }
        } catch (e: IOException) {
            release(key, shared)
            throw TunnelException("The tunnel to $targetHost:$targetPort through ${ssh.host} could not be opened: ${e.message}", e)
        }
    }

    /**
     * An authenticated session to [ssh], to run commands on the host ([SshSession.session]: its exec channels), shared
     * with the tunnels and the other sessions to the same host and user as they are; closing it releases it. Asks
     * [prompts] what the connection needs, as [open] does.
     *
     * @throws TunnelException when the host cannot be reached or refuses the authentication
     * @throws CancellationException when the user cancels a question
     */
    fun session(ssh: SshSettings, secrets: SshSecrets?, prompts: TunnelPrompts): SshSession {
        val (key, shared) = acquire(ssh, secrets, prompts)
        return SshSession(shared.session) { release(key, shared) }
    }

    /** An open session of [SshTunnels.session]: [session] until it is closed, which releases it. */
    class SshSession internal constructor(val session: ClientSession, private val onClose: () -> Unit) : AutoCloseable {
        private var closed = false

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            onClose()
        }
    }

    /** The session to [ssh], shared (counted once more), or connected: its key and itself. */
    private fun acquire(ssh: SshSettings, secrets: SshSecrets?, prompts: TunnelPrompts): Pair<String, Shared> {
        val key = listOf(ssh.host, ssh.port, ssh.user, ssh.jump, ssh.keyFile, ssh.useAgent).joinToString("|")
        val shared = synchronized(this) {
            sessions[key]?.takeIf { it.session.isOpen && it.session.isAuthenticated }?.also { it.count++ }
        } ?: connect(ssh, secrets, prompts).let { session ->
            synchronized(this) {
                // Another thread may have connected meanwhile: its session is kept, this one closed
                val existing = sessions[key]?.takeIf { it.session.isOpen && it.session.isAuthenticated }
                if (existing != null) {
                    session.close(false)
                    existing.also { it.count++ }
                } else {
                    Shared(session, 1).also { sessions[key] = it }
                }
            }
        }
        return key to shared
    }

    private fun release(key: String, shared: Shared) {
        val close = synchronized(this) {
            shared.count--
            (shared.count <= 0).also { if (it && sessions[key] === shared) sessions.remove(key) }
        }
        if (close) {
            val _ = runCatching { shared.session.close(false) }
        }
    }

    /** Closes the sessions and the client: the next tunnel starts again from the settings above (tests). */
    @Synchronized
    fun reset() {
        sessions.values.forEach { val _ = runCatching { it.session.close(true) } }
        sessions.clear()
        val _ = client?.let { runCatching { it.stop() } }
        client = null
    }

    @Synchronized
    private fun client(): SshClient = client ?: SshClient.setUpDefaultClient().also { client ->
        client.hostConfigEntryResolver = configFile?.takeIf { Files.isRegularFile(it) }?.let { ConfigFileHostEntryResolver(it) } ?: HostConfigEntryResolver.EMPTY
        client.serverKeyVerifier = KnownHostsVerifier
        client.filePasswordProvider = Passphrases
        client.keyIdentityProvider = Keys
        client.passwordIdentityProvider = Passwords
        client.userInteraction = Interaction
        client.agentFactory = Agents
        CoreModuleProperties.HEARTBEAT_INTERVAL.set(client, Duration.ofSeconds(30))
        client.start()
        this.client = client
    }

    private fun connect(ssh: SshSettings, secrets: SshSecrets?, prompts: TunnelPrompts): ClientSession {
        val client = client()
        val port = ssh.port ?: 22
        val resolved = try {
            client.hostConfigEntryResolver.resolveEffectiveHost(ssh.host, port, null, ssh.user.ifBlank { null }, ssh.jump?.ifBlank { null }, null)
        } catch (e: IOException) {
            null
        }
        val entry = resolved ?: HostConfigEntry(ssh.host, ssh.host, port, ssh.user)
        if (ssh.user.isNotBlank()) entry.username = ssh.user
        if (entry.username.isNullOrBlank()) entry.username = System.getProperty("user.name")
        ssh.jump?.takeIf { it.isNotBlank() }?.let { entry.proxyJump = it }
        val agent = if (ssh.useAgent) entry.getProperty("IdentityAgent")?.let { expandHome(it) }?.takeIf { it != "none" } ?: agent() else null
        val host = entry.hostName ?: ssh.host
        val jumps = jumps(client, entry.proxyJump)
        val request = TunnelRequest(ssh, secrets, prompts, agent, "${entry.username}@$host", host, if (entry.port > 0) entry.port else port, jumps)
        val context = AttributeRepository.ofKeyValuePair(REQUEST, request)
        val session = try {
            client.connect(entry, context, null).verify(timeout).session
        } catch (e: IOException) {
            throw request.failure("SSH: ${ssh.host} could not be reached: ${e.message}", e)
        }
        try {
            session.auth().verify(timeout)
            return session
        } catch (e: IOException) {
            session.close(true)
            throw request.failure("SSH: ${request.destination} refused the authentication: ${e.message}", e)
        }
    }

    /**
     * The jump hosts of [proxyJump] (`[user@]host[:port]`, several separated by commas, each perhaps an alias of the
     * configuration) as they are connected to, with their own jump hosts.
     */
    private fun jumps(client: SshClient, proxyJump: String?): Set<Pair<String, Int>> {
        if (proxyJump.isNullOrBlank()) return emptySet()
        return proxyJump.split(',').map { it.trim() }.filter { it.isNotEmpty() }.flatMap { hop ->
            val host = hop.substringAfter('@').let { if (it.startsWith("[")) it.substringBefore(']').removePrefix("[") else it.substringBeforeLast(':', it) }
            val port = hop.substringAfter('@').substringAfterLast("]").substringAfterLast(':', "").toIntOrNull() ?: 22
            val resolved = runCatching { client.hostConfigEntryResolver.resolveEffectiveHost(host, port, null, null, null, null) }.getOrNull()
            val hops = setOf((resolved?.hostName ?: host) to (resolved?.port?.takeIf { it > 0 } ?: port))
            hops + jumps(client, resolved?.proxyJump)
        }.toSet()
    }

    private fun expandHome(path: String): String = if (path.startsWith("~/")) home.resolve(path.substring(2)).toString() else path

    /** The request of the connection of [session]; for the jump hosts (sessions of their own), one with the defaults. */
    private fun request(session: SessionContext?): TunnelRequest {
        val client = session as? ClientSession
        client?.connectionContext?.getAttribute(REQUEST)?.let { return it }
        val address = client?.connectAddress?.let { runCatching { SshdSocketAddress.toSshdSocketAddress(it) }.getOrNull() }
        val host = address?.hostName ?: "?"
        return TunnelRequest(SshSettings(host), null, JdbcTunnels.prompts, agent(), "${client?.username ?: ""}@$host", null, null, emptySet())
    }

    private val REQUEST = AttributeRepository.AttributeKey<TunnelRequest>()

    /** What a connection needs, in the context of its session, and what happened while it connected. */
    private class TunnelRequest(
        val ssh: SshSettings,
        val secrets: SshSecrets?,
        val prompts: TunnelPrompts,
        val agent: String?,
        val destination: String,
        /** The host and port connected to, as named (the target of a jump host is reached through a local forward). */
        val host: String?,
        val port: Int?,
        /** The jump hosts on the way, connected to as named; their sessions share this request. */
        val jumps: Set<Pair<String, Int>>,
    ) {
        @Volatile
        var cancelled = false

        @Volatile
        var hostKeyProblem: String? = null

        @Volatile
        var passwordsAsked = 0

        /** The exception to throw for [message]: cancelled when the user cancelled, the host key's problem when there was one. */
        fun failure(message: String, cause: Throwable): Exception = when {
            cancelled -> CancellationException("SSH: cancelled")
            hostKeyProblem != null -> TunnelException(hostKeyProblem!!, cause)
            else -> TunnelException(message, cause)
        }
    }

    /** The keys of hosts: those of OpenSSH and those trusted, an unknown one asked to the user, a changed one refused. */
    private object KnownHostsVerifier : ServerKeyVerifier {
        override fun verifyServerKey(session: ClientSession, remoteAddress: SocketAddress, serverKey: PublicKey): Boolean {
            val request = request(session)
            // Where the session was asked to connect (the target of a jump host, not the forward reaching it)
            val address = (session.connectAddress ?: remoteAddress).let { runCatching { SshdSocketAddress.toSshdSocketAddress(it) }.getOrNull() }
            // A jump host by its own address; the target by its name, not by the local forward of the jump host reaching it
            val jump = address?.let { (it.hostName to it.port) in request.jumps } == true
            val host = (if (jump) null else request.host) ?: address?.hostName ?: remoteAddress.toString()
            val port = (if (jump) null else request.port) ?: address?.port ?: 22
            val type = KeyUtils.getKeyType(serverKey)
            val fingerprint = KeyUtils.getFingerPrint(serverKey)
            val entries = listOf(userKnownHosts, knownHosts).flatMap { file ->
                if (Files.isRegularFile(file)) runCatching { KnownHostEntry.readKnownHostEntries(file) }.getOrDefault(emptyList()) else emptyList()
            }.filter { it.isHostMatch(host, port) }
            val keys = entries.mapNotNull { entry ->
                runCatching { entry.keyEntry.resolvePublicKey(session, PublicKeyEntryResolver.IGNORING) }.getOrNull()?.let { entry to it }
            }
            if (keys.any { (entry, key) -> entry.marker == "revoked" && KeyUtils.compareKeys(key, serverKey) }) {
                request.hostKeyProblem = "SSH: the key of $host ($fingerprint) is revoked"
                return false
            }
            if (keys.any { (entry, key) -> entry.marker == null && KeyUtils.compareKeys(key, serverKey) }) return true
            if (keys.any { (entry, key) -> entry.marker == null && KeyUtils.getKeyType(key) == type }) {
                request.prompts.hostKeyChanged(host, port, type, fingerprint)
                request.hostKeyProblem = "SSH: the key of $host changed ($fingerprint); the connection is refused"
                return false
            }
            if (!request.prompts.acceptHostKey(host, port, type, fingerprint)) {
                request.hostKeyProblem = "SSH: the key of $host ($fingerprint) is not trusted"
                return false
            }
            remember(host, port, serverKey)
            return true
        }

        private fun remember(host: String, port: Int, key: PublicKey) {
            val _ = runCatching {
                Files.createDirectories(knownHosts.parent)
                val name = if (port == 22) host else "[$host]:$port"
                Files.writeString(knownHosts, "$name ${PublicKeyEntry.toString(key)}\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
            }
        }
    }

    /** The passphrase of a key: the one typed first, then asked. */
    private object Passphrases : FilePasswordProvider {
        override fun getPassword(session: SessionContext?, resource: NamedResource, retryIndex: Int): String? {
            val request = request(session)
            request.secrets?.passphrase?.takeIf { retryIndex == 0 && it.isNotEmpty() }?.let { return it }
            return request.prompts.passphrase(resource.name)
        }
    }

    /** The key file given, else the default keys that exist; a key that cannot be read (passphrase refused) is left out. */
    private object Keys : KeyIdentityProvider {
        override fun loadKeys(session: SessionContext?): Iterable<KeyPair> {
            val request = request(session)
            val files = request.ssh.keyFile?.takeIf { it.isNotBlank() }?.let { listOf(Paths.get(expandHome(it))) } ?: defaultKeys
            return files.filter { Files.isRegularFile(it) }.flatMap { file ->
                runCatching {
                    Files.newInputStream(file).use { input ->
                        SecurityUtils.loadKeyPairIdentities(session, NamedResource.ofName(file.toString()), input, Passphrases)?.toList().orEmpty()
                    }
                }.getOrDefault(emptyList())
            }
        }
    }

    /** The password typed first; then asked ([Interaction.resolveAuthPasswordAttempt]). */
    private object Passwords : PasswordIdentityProvider {
        override fun loadPasswords(session: SessionContext?): Iterable<String> =
            listOfNotNull(request(session).secrets?.password?.takeIf { it.isNotEmpty() })
    }

    private object Interaction : UserInteraction {
        override fun isInteractionAllowed(session: ClientSession?): Boolean = true

        override fun interactive(session: ClientSession, name: String?, instruction: String?, lang: String?, prompt: Array<out String>, echo: BooleanArray): Array<String>? {
            if (prompt.isEmpty()) return emptyArray()
            val request = request(session)
            val answers = request.prompts.keyboardInteractive(request.destination, name.orEmpty(), instruction.orEmpty(), prompt.indices.map { prompt[it] to echo[it] })
            if (answers == null) request.cancelled = true
            return answers?.toTypedArray()
        }

        override fun getUpdatedPassword(session: ClientSession?, prompt: String?, lang: String?): String? = null

        override fun resolveAuthPasswordAttempt(session: ClientSession): String? {
            val request = request(session)
            val failed = request.passwordsAsked > 0 || request.secrets?.password?.isNotEmpty() == true
            request.passwordsAsked++
            return request.prompts.password(request.destination, failed).also { if (it == null) request.cancelled = true }
        }
    }

    /** The agent of the connection, if it has one and it can be reached; else none. */
    private object Agents : SshAgentFactory {
        override fun getChannelForwardingFactories(manager: FactoryManager?): List<ChannelFactory> = emptyList()

        override fun createClient(session: Session?, manager: FactoryManager?): SshAgent =
            request(session).agent?.let { SshAgents.client(it) } ?: SshAgents.none()

        override fun createServer(service: ConnectionService?): SshAgentServer = throw UnsupportedOperationException("No agent forwarding")
    }
}
