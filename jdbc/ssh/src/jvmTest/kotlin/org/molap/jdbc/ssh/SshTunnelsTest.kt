/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.ssh

import org.apache.sshd.common.config.keys.KeyUtils
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyEncryptionContext
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.forward.AcceptAllForwardingFilter
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.h2.tools.Server
import org.junit.Assume.assumeTrue
import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.DatabaseSource
import org.molap.jdbc.JdbcConnections
import org.molap.jdbc.JdbcTunnels
import org.molap.jdbc.JdbcUrls
import org.molap.jdbc.SshSecrets
import org.molap.jdbc.SshSettings
import org.molap.jdbc.TunnelException
import org.molap.jdbc.TunnelPrompts
import org.molap.jdbc.read
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyPair
import java.security.PublicKey
import java.sql.DriverManager
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * SSH tunnels to an H2 server through SSH servers of MINA in the test: passwords, keys (with a passphrase), the
 * questions asked, the keys of the hosts (unknown, trusted, changed), the sessions shared, a jump host, and the agent
 * of OpenSSH when it is installed. The files of OpenSSH of the user are not read.
 */
class SshTunnelsTest {
    private val folder: Path = Files.createTempDirectory("ssh-tunnels")
    private lateinit var h2: Server
    private val servers = ArrayList<SshServer>()
    private val prompts = RecordingPrompts()
    private var allowed: PublicKey? = null

    private class RecordingPrompts : TunnelPrompts {
        val passwords = ArrayDeque<String?>()
        val asked = ArrayList<String>()
        var trust = true
        var passphrase: String? = null

        override fun password(destination: String, failed: Boolean): String? {
            asked += "password $destination ${if (failed) "failed" else "first"}"
            return passwords.removeFirstOrNull()
        }

        override fun passphrase(file: String): String? = passphrase.also { asked += "passphrase" }

        override fun keyboardInteractive(destination: String, name: String, instruction: String, prompts: List<Pair<String, Boolean>>): List<String>? {
            asked += "interactive"
            return passwords.removeFirstOrNull()?.let { answer -> prompts.map { answer } }
        }

        override fun acceptHostKey(host: String, port: Int, keyType: String, fingerprint: String): Boolean = trust.also { asked += "accept $port" }

        override fun hostKeyChanged(host: String, port: Int, keyType: String, fingerprint: String) {
            asked += "changed $port"
        }
    }

    @BeforeTest
    fun start() {
        SshTunnels.reset()
        SshTunnels.configFile = null
        SshTunnels.userKnownHosts = folder.resolve("openssh_known_hosts")
        SshTunnels.knownHosts = folder.resolve("known_hosts")
        SshTunnels.defaultKeys = emptyList()
        SshTunnels.agent = { null }
        JdbcTunnels.prompts = prompts
        h2 = Server.createTcpServer("-tcpPort", "0", "-ifNotExists").start()
        DriverManager.getConnection("jdbc:h2:tcp://localhost:${h2.port}/mem:ssh;DB_CLOSE_DELAY=-1").use { connection ->
            connection.createStatement().use { s ->
                s.execute("CREATE TABLE IF NOT EXISTS item (id INTEGER PRIMARY KEY, name VARCHAR(10))")
                s.execute("MERGE INTO item VALUES (1, 'a'), (2, 'b')")
            }
        }
    }

    @AfterTest
    fun stop() {
        SshTunnels.reset()
        JdbcTunnels.prompts = TunnelPrompts.None
        servers.forEach { val _ = runCatching { it.stop(true) } }
        h2.stop()
        folder.toFile().deleteRecursively()
    }

    /** An SSH server on 127.0.0.1 with the user ada (password secret, or the key [allowed]), forwarding anywhere. */
    private fun sshServer(name: String = "server"): SshServer = SshServer.setUpDefaultServer().apply {
        host = "127.0.0.1"
        port = 0
        keyPairProvider = SimpleGeneratorHostKeyProvider(folder.resolve("$name.key"))
        setPasswordAuthenticator { user, password, _ -> user == "ada" && password == "secret" }
        setPublickeyAuthenticator { user, key, _ -> user == "ada" && allowed?.let { KeyUtils.compareKeys(it, key) } == true }
        forwardingFilter = AcceptAllForwardingFilter.INSTANCE
        start()
        servers += this
    }

    private fun settings(ssh: SshSettings) = ConnectionSettings("h2", host = "localhost", port = h2.port, database = "mem:ssh", ssh = ssh)

    private fun readItems(settings: ConnectionSettings, secrets: SshSecrets?): Int =
        JdbcConnections.connect(settings, null, secrets) { null }.use { it.read(DatabaseSource.Query("SELECT * FROM item")).frame.rowCount }

    @Test
    fun urls() {
        assertEquals("db.example.com" to 5432, JdbcUrls.endpoint("jdbc:postgresql://db.example.com:5432/sales"))
        assertEquals("db" to null, JdbcUrls.endpoint("jdbc:mysql://db/shop"))
        assertEquals("::1" to 1433, JdbcUrls.endpoint("jdbc:sqlserver://[::1]:1433;databaseName=x"))
        assertEquals("localhost" to 9092, JdbcUrls.endpoint("jdbc:h2:tcp://localhost:9092/mem:x"))
        assertEquals(null, JdbcUrls.endpoint("jdbc:sqlite:/tmp/x.db"))
        assertEquals("jdbc:postgresql://127.0.0.1:61000/sales?ssl=true", JdbcUrls.withEndpoint("jdbc:postgresql://db:5432/sales?ssl=true", "127.0.0.1", 61000))
        assertEquals("jdbc:mysql://127.0.0.1:61000/shop", JdbcUrls.withEndpoint("jdbc:mysql://db/shop", "127.0.0.1", 61000))
    }

    @Test
    fun passwordAndUnknownHostTrustedOnce() {
        val server = sshServer()
        val ssh = SshSettings("127.0.0.1", server.port, "ada", useAgent = false)
        assertEquals(2, readItems(settings(ssh), SshSecrets(password = "secret")))
        assertEquals(listOf("accept ${server.port}"), prompts.asked)
        assertTrue(Files.readString(SshTunnels.knownHosts).startsWith("[127.0.0.1]:${server.port} "))

        // Known from now on, also after the applications restart
        SshTunnels.reset()
        prompts.asked.clear()
        assertEquals(2, readItems(settings(ssh), SshSecrets(password = "secret")))
        assertEquals(emptyList(), prompts.asked)
    }

    @Test
    fun unknownHostRefused() {
        val server = sshServer()
        prompts.trust = false
        val e = assertFailsWith<TunnelException> { readItems(settings(SshSettings("127.0.0.1", server.port, "ada", useAgent = false)), SshSecrets(password = "secret")) }
        assertTrue("not trusted" in e.message!!, e.message)
        assertFalse(Files.exists(SshTunnels.knownHosts))
    }

    @Test
    fun passwordAskedAgainAndCancelled() {
        val server = sshServer()
        val ssh = SshSettings("127.0.0.1", server.port, "ada", useAgent = false)
        prompts.passwords += listOf("wrong", "secret")
        assertEquals(2, readItems(settings(ssh), null))
        assertTrue(prompts.asked.any { it.startsWith("password ada@127.0.0.1") || it == "interactive" }, prompts.asked.toString())

        SshTunnels.reset()
        prompts.asked.clear()
        // Nothing answered: cancelled
        assertFailsWith<CancellationException> { readItems(settings(ssh), null) }
    }

    @Test
    fun keysWithAndWithoutPassphrase() {
        val server = sshServer()
        val pair = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256)
        allowed = pair.public
        val plain = writeKey(pair, "id_plain", null)
        assertEquals(2, readItems(settings(SshSettings("127.0.0.1", server.port, "ada", keyFile = plain.toString(), useAgent = false)), null))

        SshTunnels.reset()
        val protected = writeKey(pair, "id_protected", "words")
        prompts.passphrase = "words"
        prompts.asked.clear()
        assertEquals(2, readItems(settings(SshSettings("127.0.0.1", server.port, "ada", keyFile = protected.toString(), useAgent = false)), null))
        assertTrue("passphrase" in prompts.asked)

        // The passphrase typed in the dialog first
        SshTunnels.reset()
        prompts.asked.clear()
        assertEquals(2, readItems(settings(SshSettings("127.0.0.1", server.port, "ada", keyFile = protected.toString(), useAgent = false)), SshSecrets(passphrase = "words")))
        assertFalse("passphrase" in prompts.asked)
    }

    private fun writeKey(pair: KeyPair, name: String, passphrase: String?): Path {
        val file = folder.resolve(name)
        val context = passphrase?.let { OpenSSHKeyEncryptionContext().apply { password = it; cipherName = "AES"; cipherMode = "CTR"; cipherType = "256" } }
        Files.newOutputStream(file).use { OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(pair, "test", context, it) }
        val _ = runCatching { Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------")) }
        Files.writeString(folder.resolve("$name.pub"), PublicKeyEntry.toString(pair.public) + " test\n")
        return file
    }

    @Test
    fun changedHostKeyRefused() {
        val server = sshServer()
        val other = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256)
        // OpenSSH knows another key of the same type for this host
        val serverKey = server.keyPairProvider.loadKeys(null).first().public
        val known = KeyUtils.generateKeyPair(KeyUtils.getKeyType(serverKey), KeyUtils.getKeySize(serverKey))
        Files.writeString(SshTunnels.userKnownHosts, "[127.0.0.1]:${server.port} ${PublicKeyEntry.toString(known.public)}\n")
        val e = assertFailsWith<TunnelException> { readItems(settings(SshSettings("127.0.0.1", server.port, "ada", useAgent = false)), SshSecrets(password = "secret")) }
        assertTrue("changed" in e.message!!, e.message)
        assertEquals(listOf("changed ${server.port}"), prompts.asked)
        assertTrue(other.public != null)
    }

    @Test
    fun sessionSharedByTheConnections() {
        val server = sshServer()
        val settings = settings(SshSettings("127.0.0.1", server.port, "ada", useAgent = false))
        val secrets = SshSecrets(password = "secret")
        val first = JdbcConnections.connect(settings, null, secrets) { null }
        val second = JdbcConnections.connect(settings, null, secrets) { null }
        assertEquals(1, server.activeSessions.size)
        first.close()
        assertTrue(second.connection.isValid(1))
        second.close()
        waitFor { server.activeSessions.isEmpty() }
    }

    @Test
    fun jumpHost() {
        val jump = sshServer("jump")
        val target = sshServer("target")
        val ssh = SshSettings("127.0.0.1", target.port, "ada", useAgent = false, jump = "ada@127.0.0.1:${jump.port}")
        prompts.passwords += listOf("secret", "secret")
        assertEquals(2, readItems(settings(ssh), SshSecrets(password = "secret")))
        assertTrue("accept ${jump.port}" in prompts.asked && "accept ${target.port}" in prompts.asked, "jump ${jump.port}, target ${target.port}: ${prompts.asked}")
        // Both trusted under their own addresses, not under the local forward reaching the target
        val known = Files.readAllLines(SshTunnels.knownHosts).map { it.substringBefore(' ') }
        assertEquals(listOf("[127.0.0.1]:${jump.port}", "[127.0.0.1]:${target.port}"), known)
    }

    /** The agent of OpenSSH, given a key with ssh-add. */
    @Test
    fun agentOfOpenSsh() {
        val agentBinary = listOf("/usr/bin/ssh-agent", "/opt/homebrew/bin/ssh-agent", "/usr/local/bin/ssh-agent").firstOrNull { File(it).canExecute() }
        val addBinary = agentBinary?.replace("ssh-agent", "ssh-add")
        assumeTrue("No ssh-agent", agentBinary != null && File(addBinary!!).canExecute())
        val server = sshServer()
        val pair = KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256)
        allowed = pair.public
        val key = writeKey(pair, "id_agent", null)
        val socket = Files.createTempDirectory("agent").resolve("a.sock")
        val agent = ProcessBuilder(agentBinary, "-D", "-a", socket.toString()).redirectErrorStream(true).start()
        try {
            waitFor { Files.exists(socket) }
            val add = ProcessBuilder(addBinary, key.toString()).also { it.environment()["SSH_AUTH_SOCK"] = socket.toString() }.redirectErrorStream(true).start()
            assertTrue(add.waitFor(10, TimeUnit.SECONDS) && add.exitValue() == 0, add.inputStream.readAllBytes().decodeToString())
            SshTunnels.agent = { socket.toString() }
            // Neither key file nor password: the agent signs
            assertEquals(2, readItems(settings(SshSettings("127.0.0.1", server.port, "ada", useAgent = true)), null))
            assertFalse(prompts.asked.any { it.startsWith("password") || it == "passphrase" }, prompts.asked.toString())
        } finally {
            agent.destroy()
            socket.parent.toFile().deleteRecursively()
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "Timed out" }
            Thread.sleep(20)
        }
    }
}
