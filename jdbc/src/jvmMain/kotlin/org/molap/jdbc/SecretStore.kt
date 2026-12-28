/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * The passwords the user asked to keep: in the keychain of the system, never in a file of
 * ours. The macOS Keychain (Security.framework) and the Credential Manager of Windows through the foreign functions of
 * the JDK; libsecret through `secret-tool` on Linux, the password given on its standard input. [available] is false
 * where there is none: the passwords are then kept in memory only.
 *
 * @author Luc Girardin
 */
interface SecretStore {
    /** Whether the secrets can be kept. */
    val available: Boolean

    /** The secret of [account] under [service], null when there is none. */
    fun get(service: String, account: String): String?

    /** Keeps the [secret] of the [account] under the [service], in place of the one there was. */
    fun put(service: String, account: String, secret: String)

    /** Forgets the secret of the [account] under the [service]. */
    fun delete(service: String, account: String)

    /** No keychain: nothing kept. */
    object None : SecretStore {
        override val available = false
        override fun get(service: String, account: String): String? = null
        override fun put(service: String, account: String, secret: String) {}
        override fun delete(service: String, account: String) {}
    }

    companion object {
        /** The keychain of this system, or [None]. */
        val system: SecretStore by lazy {
            val os = System.getProperty("os.name").lowercase()
            runCatching {
                when {
                    "mac" in os -> MacKeychain()
                    "win" in os -> WindowsCredentials()
                    else -> SecretTool().takeIf { it.available }
                }
            }.getOrNull() ?: None
        }
    }
}

/** The login keychain of macOS, through the generic passwords of Security.framework. */
private class MacKeychain : SecretStore {
    private val linker = Linker.nativeLinker()
    private val security = SymbolLookup.libraryLookup("/System/Library/Frameworks/Security.framework/Security", Arena.global())
    private val foundation = SymbolLookup.libraryLookup("/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation", Arena.global())
    private val address = ValueLayout.ADDRESS
    private val int = ValueLayout.JAVA_INT

    private fun function(lookup: SymbolLookup, name: String, descriptor: FunctionDescriptor): MethodHandle =
        linker.downcallHandle(lookup.find(name).orElseThrow(), descriptor)

    // OSStatus SecKeychainAddGenericPassword(keychain, serviceLength, service, accountLength, account, passwordLength, password, item*)
    private val add = function(security, "SecKeychainAddGenericPassword", FunctionDescriptor.of(int, address, int, address, int, address, int, address, address))

    // OSStatus SecKeychainFindGenericPassword(keychains, serviceLength, service, accountLength, account, passwordLength*, password**, item*)
    private val find = function(security, "SecKeychainFindGenericPassword", FunctionDescriptor.of(int, address, int, address, int, address, address, address, address))

    // OSStatus SecKeychainItemModifyAttributesAndData(item, attributes, length, data)
    private val modify = function(security, "SecKeychainItemModifyAttributesAndData", FunctionDescriptor.of(int, address, address, int, address))
    private val free = function(security, "SecKeychainItemFreeContent", FunctionDescriptor.of(int, address, address))
    private val delete = function(security, "SecKeychainItemDelete", FunctionDescriptor.of(int, address))
    private val release = function(foundation, "CFRelease", FunctionDescriptor.ofVoid(address))

    override val available = true

    /** The item of [account] under [service] with its password (when [withPassword]), or null; the item released by [block]'s caller. */
    private fun <T> withItem(service: String, account: String, withPassword: Boolean, block: (MemorySegment?, String?) -> T): T = Arena.ofConfined().use { arena ->
        val s = arena.allocateFrom(service)
        val a = arena.allocateFrom(account)
        val length = arena.allocate(int)
        val data = arena.allocate(address)
        val item = arena.allocate(address)
        val status = find.invokeWithArguments(
            MemorySegment.NULL, s.byteSize().toInt() - 1, s, a.byteSize().toInt() - 1, a,
            if (withPassword) length else MemorySegment.NULL, if (withPassword) data else MemorySegment.NULL, item,
        ) as Int
        if (status == ITEM_NOT_FOUND) return@use block(null, null)
        check(status == 0) { "Keychain: error $status" }
        val itemRef = item.get(address, 0)
        val secret = if (withPassword) {
            val bytes = data.get(address, 0).reinterpret(length.get(int, 0).toLong())
            String(bytes.toArray(ValueLayout.JAVA_BYTE), Charsets.UTF_8).also { free.invokeWithArguments(MemorySegment.NULL, data.get(address, 0)) }
        } else {
            null
        }
        try {
            block(itemRef, secret)
        } finally {
            release.invokeWithArguments(itemRef)
        }
    }

    override fun get(service: String, account: String): String? = withItem(service, account, true) { _, secret -> secret }

    override fun put(service: String, account: String, secret: String) {
        Arena.ofConfined().use { arena ->
            val bytes = secret.toByteArray(Charsets.UTF_8)
            val password = arena.allocate(bytes.size.toLong().coerceAtLeast(1)).also { MemorySegment.copy(bytes, 0, it, ValueLayout.JAVA_BYTE, 0, bytes.size) }
            val updated = withItem(service, account, false) { item, _ ->
                item?.let { modify.invokeWithArguments(it, MemorySegment.NULL, bytes.size, password) as Int }
            }
            if (updated != null) {
                check(updated == 0) { "Keychain: error $updated" }
                return
            }
            val s = arena.allocateFrom(service)
            val a = arena.allocateFrom(account)
            val status = add.invokeWithArguments(MemorySegment.NULL, s.byteSize().toInt() - 1, s, a.byteSize().toInt() - 1, a, bytes.size, password, MemorySegment.NULL) as Int
            check(status == 0) { "Keychain: error $status" }
        }
    }

    override fun delete(service: String, account: String) {
        withItem(service, account, false) { item, _ -> item?.let { delete.invokeWithArguments(it) } }
    }

    private companion object {
        const val ITEM_NOT_FOUND = -25300
    }
}

/** The Credential Manager of Windows: generic credentials named `<service>/<account>`. */
private class WindowsCredentials : SecretStore {
    private val linker = Linker.nativeLinker()
    private val advapi = SymbolLookup.libraryLookup("Advapi32", Arena.global())
    private val address = ValueLayout.ADDRESS
    private val int = ValueLayout.JAVA_INT

    // CREDENTIALW: Flags, Type, TargetName, Comment, LastWritten (FILETIME), CredentialBlobSize, CredentialBlob, Persist,
    // AttributeCount, Attributes, TargetAlias, UserName
    private val layout = java.lang.foreign.MemoryLayout.structLayout(
        int.withName("Flags"), int.withName("Type"), address.withName("TargetName"), address.withName("Comment"),
        ValueLayout.JAVA_LONG.withName("LastWritten"), int.withName("CredentialBlobSize"), java.lang.foreign.MemoryLayout.paddingLayout(4),
        address.withName("CredentialBlob"), int.withName("Persist"), int.withName("AttributeCount"), address.withName("Attributes"),
        address.withName("TargetAlias"), address.withName("UserName"),
    )
    private val write = linker.downcallHandle(advapi.find("CredWriteW").orElseThrow(), FunctionDescriptor.of(int, address, int))
    private val read = linker.downcallHandle(advapi.find("CredReadW").orElseThrow(), FunctionDescriptor.of(int, address, int, int, address))
    private val remove = linker.downcallHandle(advapi.find("CredDeleteW").orElseThrow(), FunctionDescriptor.of(int, address, int, int))
    private val free = linker.downcallHandle(advapi.find("CredFree").orElseThrow(), FunctionDescriptor.ofVoid(address))

    override val available = true

    private fun Arena.wide(text: String): MemorySegment {
        val bytes = (text + "\u0000").toByteArray(Charsets.UTF_16LE)
        return allocate(bytes.size.toLong()).also { MemorySegment.copy(bytes, 0, it, ValueLayout.JAVA_BYTE, 0, bytes.size) }
    }

    override fun get(service: String, account: String): String? = Arena.ofConfined().use { arena ->
        val pointer = arena.allocate(address)
        if ((read.invokeWithArguments(arena.wide("$service/$account"), GENERIC, 0, pointer) as Int) == 0) return@use null
        val credential = pointer.get(address, 0).reinterpret(layout.byteSize())
        try {
            val size = credential.get(int, layout.byteOffset(java.lang.foreign.MemoryLayout.PathElement.groupElement("CredentialBlobSize")))
            val blob = credential.get(address, layout.byteOffset(java.lang.foreign.MemoryLayout.PathElement.groupElement("CredentialBlob"))).reinterpret(size.toLong())
            String(blob.toArray(ValueLayout.JAVA_BYTE), Charsets.UTF_8)
        } finally {
            free.invokeWithArguments(credential)
        }
    }

    override fun put(service: String, account: String, secret: String) {
        Arena.ofConfined().use { arena ->
            val bytes = secret.toByteArray(Charsets.UTF_8)
            val blob = arena.allocate(bytes.size.toLong().coerceAtLeast(1)).also { MemorySegment.copy(bytes, 0, it, ValueLayout.JAVA_BYTE, 0, bytes.size) }
            val credential = arena.allocate(layout)
            fun offset(name: String) = layout.byteOffset(java.lang.foreign.MemoryLayout.PathElement.groupElement(name))
            credential.set(int, offset("Type"), GENERIC)
            credential.set(address, offset("TargetName"), arena.wide("$service/$account"))
            credential.set(int, offset("CredentialBlobSize"), bytes.size)
            credential.set(address, offset("CredentialBlob"), blob)
            credential.set(int, offset("Persist"), LOCAL_MACHINE)
            credential.set(address, offset("UserName"), arena.wide(account))
            check((write.invokeWithArguments(credential, 0) as Int) != 0) { "Credential Manager: the password could not be kept" }
        }
    }

    override fun delete(service: String, account: String) {
        Arena.ofConfined().use { arena -> remove.invokeWithArguments(arena.wide("$service/$account"), GENERIC, 0) }
    }

    private companion object {
        const val GENERIC = 1
        const val LOCAL_MACHINE = 2
    }
}

/** libsecret through its command `secret-tool` (the attributes `service` and `account`), the password on stdin. */
private class SecretTool : SecretStore {
    override val available: Boolean = runCatching { run(listOf("secret-tool", "--version"), null).first == 0 }.getOrDefault(false)

    private fun run(command: List<String>, input: String?): Pair<Int, String> = runCommand(command, input)

    override fun get(service: String, account: String): String? =
        run(listOf("secret-tool", "lookup", "service", service, "account", account), null).takeIf { it.first == 0 }?.second?.removeSuffix("\n")

    override fun put(service: String, account: String, secret: String) {
        val (status, _) = run(listOf("secret-tool", "store", "--label=$service: $account", "service", service, "account", account), secret)
        check(status == 0) { "secret-tool: the password could not be kept" }
    }

    override fun delete(service: String, account: String) {
        run(listOf("secret-tool", "clear", "service", service, "account", account), null)
    }
}

/**
 * The exit status and the standard output of [command], [input] given on its standard input; -1 and no output when it
 * has not ended after [timeoutSeconds] (secret-tool waiting for a locked keyring to be unlocked), the process then
 * killed. The output is read while waiting, so that the wait times out rather than the read blocking for ever; the
 * standard error, not read, is discarded so that it cannot fill and block the command.
 */
internal fun runCommand(command: List<String>, input: String?, timeoutSeconds: Long = 30): Pair<Int, String> {
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val output = CompletableFuture<String>()
    Thread({ output.complete(runCatching { process.inputStream.readBytes().decodeToString() }.getOrDefault("")) }, "${command.first()} output").apply {
        isDaemon = true
        start()
    }
    process.outputStream.use { out -> input?.let { out.write(it.toByteArray(Charsets.UTF_8)) } }
    if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        return -1 to ""
    }
    return process.exitValue() to runCatching { output.get(timeoutSeconds, TimeUnit.SECONDS) }.getOrDefault("")
}
