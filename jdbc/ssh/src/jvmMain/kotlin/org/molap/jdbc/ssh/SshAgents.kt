/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.ssh

import org.apache.sshd.agent.SshAgent
import org.apache.sshd.agent.common.AbstractAgentProxy
import org.apache.sshd.common.util.buffer.Buffer
import org.apache.sshd.common.util.buffer.ByteArrayBuffer
import java.io.EOFException
import java.io.IOException
import java.io.RandomAccessFile
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Paths
import java.security.PublicKey

/**
 * The SSH agents of the user, as OpenSSH reaches them: the Unix socket of `SSH_AUTH_SOCK` on macOS and Linux (or of
 * IdentityAgent in `~/.ssh/config`, as for 1Password), the named pipe of OpenSSH on Windows (1Password uses it too).
 * One connection per request, as the agent answers each on its own.
 *
 * @author Luc Girardin
 */
object SshAgents {
    private const val WINDOWS_PIPE = """\\.\pipe\openssh-ssh-agent"""

    /** Where the agent of the user listens: `SSH_AUTH_SOCK`, else the pipe of OpenSSH on Windows; null for none. */
    fun defaultAddress(): String? =
        System.getenv("SSH_AUTH_SOCK")?.takeIf { it.isNotBlank() }
            ?: WINDOWS_PIPE.takeIf { System.getProperty("os.name").lowercase().startsWith("windows") }

    /** The agent at [address] (a Unix socket or a Windows pipe); none when it is not there. */
    fun client(address: String): SshAgent {
        val pipe = address.startsWith("""\\.\pipe\""")
        if (!pipe && !Files.exists(Paths.get(address))) return none()
        return AgentClient(address, pipe)
    }

    /** An agent without keys. */
    fun none(): SshAgent = object : AbstractAgentProxy(null) {
        override fun getIdentities(): Iterable<Map.Entry<PublicKey, String>> = emptyList()

        override fun request(buffer: Buffer): Buffer = throw IOException("No SSH agent")

        override fun isOpen(): Boolean = true
    }

    private class AgentClient(private val address: String, private val pipe: Boolean) : AbstractAgentProxy(null) {
        override fun isOpen(): Boolean = true

        /** An agent that cannot be reached is one without keys, so that the other methods are tried. */
        override fun getIdentities(): Iterable<Map.Entry<PublicKey, String>> = try {
            super.getIdentities()
        } catch (e: IOException) {
            emptyList()
        }

        /** Writes the request (with its length), reads the answer (without its length). */
        override fun request(buffer: Buffer): Buffer {
            val request = buffer.array().copyOfRange(buffer.rpos(), buffer.wpos())
            return ByteArrayBuffer(if (pipe) pipeRequest(request) else socketRequest(request))
        }

        private fun socketRequest(request: ByteArray): ByteArray =
            SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
                channel.connect(UnixDomainSocketAddress.of(address))
                val out = ByteBuffer.wrap(request)
                while (out.hasRemaining()) channel.write(out)
                val length = read(channel, 4).let { ByteBuffer.wrap(it).int }
                if (length < 0 || length > MAX_ANSWER) throw IOException("Illogical answer of the SSH agent: $length bytes")
                read(channel, length)
            }

        private fun pipeRequest(request: ByteArray): ByteArray =
            RandomAccessFile(address, "rw").use { file ->
                file.write(request)
                val length = file.readInt()
                if (length < 0 || length > MAX_ANSWER) throw IOException("Illogical answer of the SSH agent: $length bytes")
                ByteArray(length).also { file.readFully(it) }
            }

        private fun read(channel: SocketChannel, count: Int): ByteArray {
            val buffer = ByteBuffer.allocate(count)
            while (buffer.hasRemaining()) if (channel.read(buffer) < 0) throw EOFException("The SSH agent closed the connection")
            return buffer.array()
        }
    }

    private const val MAX_ANSWER = 256 * 1024
}
