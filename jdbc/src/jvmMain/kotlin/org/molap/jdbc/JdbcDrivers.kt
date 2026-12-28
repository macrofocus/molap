/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.net.ProxySelector
import java.net.URI
import java.net.URLClassLoader
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.sql.Driver
import java.sql.SQLException
import java.time.Duration
import java.util.ServiceLoader
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * A driver that can be downloaded: the files of its closure (the driver and what it needs), each with its SHA-256,
 * fixed when the vendor module was built, and its licence.
 *
 * @author Luc Girardin
 */
data class DriverManifest(
    val id: String,
    val title: String,
    val version: String,
    val files: List<DriverFile>,
    val licence: DriverLicence?,
) {
    /** The size of the files, in bytes. */
    val size: Long get() = files.sumOf { it.size }
}

/**
 * A file of a driver, by its path in a Maven repository; of one [platform] only (`macos-aarch64`), or of all.
 *
 * @author Luc Girardin
 */
data class DriverFile(val path: String, val sha256: String, val size: Long, val platform: String? = null) {
    /** The name of the file, without its folders. */
    val name: String get() = path.substringAfterLast('/')
}

/**
 * The licence of a driver, which the user accepts before its first download when [acceptance] (the vendors' own).
 *
 * @author Luc Girardin
 */
data class DriverLicence(val name: String, val url: String?, val acceptance: Boolean)

/**
 * Where the driver of a vendor comes from, the first available of its [JdbcVendor.drivers].
 *
 * @author Luc Girardin
 */
sealed class DriverStatus(val ref: DriverRef?) {
    /** Bundled with the application. */
    class ClassPath(ref: DriverRef) : DriverStatus(ref)

    /** The files the user added. */
    class Custom(ref: DriverRef, val files: List<File>) : DriverStatus(ref)

    /** Downloaded before, its files checked against the [manifest]. */
    class Downloaded(ref: DriverRef, val manifest: DriverManifest) : DriverStatus(ref)

    /** To download, not yet downloaded. */
    class Available(ref: DriverRef, val manifest: DriverManifest) : DriverStatus(ref)

    /** Neither bundled nor downloadable: the user adds its files. */
    class Missing(ref: DriverRef?) : DriverStatus(ref)
}

/**
 * The JDBC drivers of the vendors: bundled (on the class path), added by the user, or downloaded on demand from Maven
 * Central (or a mirror, [repository]) against the manifests of the vendor modules, `META-INF/molap-jdbc/drivers.json`
 * on the class path, the files checked against their SHA-256. Downloaded and added drivers are kept in [directory]
 * (shared by the Macrofocus applications) and loaded each by a class loader of its own, apart from the application.
 *
 * Connections go through [Driver.connect] on the driver loaded, rather than through [java.sql.DriverManager], which
 * refuses a driver of another class loader than the caller's.
 *
 * @author Luc Girardin
 */
object JdbcDrivers {
    /** Where the drivers are kept: `<UserData>/drivers/<driver>/<version>/` and `<UserData>/drivers/custom/<class>/`. */
    @Volatile
    var directory: File = File(UserData.directory, "drivers")

    /** The Maven repository the drivers are downloaded from (a mirror of Maven Central: Artifactory, Nexus…). */
    @Volatile
    var repository: String = System.getProperty("macrofocus.drivers.repository")?.takeIf { it.isNotBlank() } ?: "https://repo1.maven.org/maven2/"

    private val registered = ConcurrentHashMap<String, DriverManifest>()
    private val instances = ConcurrentHashMap<String, Driver>()
    private val loaders = ConcurrentHashMap<String, URLClassLoader>()

    private val loadedManifests: Map<String, DriverManifest> by lazy {
        val found = LinkedHashMap<String, DriverManifest>()
        JdbcVendor::class.java.classLoader.getResources(MANIFESTS).asSequence().forEach { url ->
            runCatching { url.openStream().use { parse(it.readBytes().decodeToString()) } }.getOrNull()?.forEach { found[it.id] = it }
        }
        found
    }

    /** The drivers that can be downloaded, by id. */
    val manifests: Map<String, DriverManifest> get() = loadedManifests + registered

    // A signed manifest: newer drivers without a new release, from a URL the application
    // gives with the keys it trusts

    /** The public keys of [text]: Ed25519, X.509 in Base64, one per line, `#` starting a comment. */
    fun publicKeys(text: String): List<java.security.PublicKey> =
        text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.mapNotNull { key ->
            runCatching {
                java.security.KeyFactory.getInstance("Ed25519").generatePublic(java.security.spec.X509EncodedKeySpec(java.util.Base64.getDecoder().decode(key)))
            }.getOrNull()
        }

    /** When the manifest in use was issued (epoch seconds), 0 for those of the modules alone. */
    @Volatile
    var issued: Long = 0
        private set

    /**
     * Uses the signed manifest [json] (signature [signature], Base64) when one of [keys] signed it and it is not older
     * than the one in use: its drivers replace those of the same id. False when it is not used.
     */
    fun useSignedManifest(json: String, signature: String, keys: List<java.security.PublicKey>): Boolean {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val signed = runCatching { java.util.Base64.getDecoder().decode(signature.trim()) }.getOrNull() ?: return false
        val valid = keys.any { key ->
            runCatching { java.security.Signature.getInstance("Ed25519").apply { initVerify(key); update(bytes) }.verify(signed) }.getOrDefault(false)
        }
        if (!valid) return false
        val time = runCatching { Json.parseToJsonElement(json).jsonObject["issued"]?.jsonPrimitive?.longOrNull }.getOrNull() ?: return false
        if (time < issued) return false
        parse(json).forEach { registered[it.id] = it }
        issued = time
        return true
    }

    /**
     * The manifest of [url] (and `<url>.sig`) signed by one of [keys]: fetched at most once a [maxAgeHours], kept in
     * [directory] for the computers offline, used when valid ([useSignedManifest]). Nothing without [keys].
     */
    fun updateManifest(url: String, keys: List<java.security.PublicKey>, maxAgeHours: Long = 24): Boolean {
        if (keys.isEmpty()) return false
        val cached = File(directory, "manifest.json")
        val cachedSignature = File(directory, "manifest.json.sig")
        // The one kept first, which the one fetched replaces when newer
        if (cached.isFile && cachedSignature.isFile) useSignedManifest(cached.readText(), cachedSignature.readText(), keys)
        if (cached.isFile && System.currentTimeMillis() - cached.lastModified() < maxAgeHours * 3_600_000) return issued > 0
        return try {
            val client = HttpClient.newBuilder().proxy(ProxySelector.getDefault()).followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build()
            fun fetch(address: String) = client.send(HttpRequest.newBuilder(URI(address)).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofString())
                .takeIf { it.statusCode() == 200 }?.body()
            val json = fetch(url) ?: return issued > 0
            val signature = fetch("$url.sig") ?: return issued > 0
            if (useSignedManifest(json, signature, keys)) {
                directory.mkdirs()
                cached.writeText(json)
                cachedSignature.writeText(signature)
            }
            issued > 0
        } catch (e: Exception) {
            issued > 0
        }
    }

    /** Adds the drivers of [json] (a manifest) to those that can be downloaded: tests, a newer manifest. */
    fun register(json: String) {
        parse(json).forEach { registered[it.id] = it }
    }

    /**
     * The drivers of a manifest, `{"drivers": [{"id", "title", "version", "licence": {…}, "files": [{"path", "sha256",
     * "size", "platform"}]}]}`, with the files of this platform ([platform]); not those that have none for it.
     */
    fun parse(json: String): List<DriverManifest> =
        Json.parseToJsonElement(json).jsonObject["drivers"]!!.jsonArray.mapNotNull { element ->
            val driver = element.jsonObject
            DriverManifest(
                id = driver.text("id")!!,
                title = driver.text("title") ?: driver.text("id")!!,
                version = driver.text("version")!!,
                files = driver["files"]!!.jsonArray.map { file ->
                    val f = file.jsonObject
                    DriverFile(f.text("path")!!, f.text("sha256")!!.lowercase(), f["size"]?.jsonPrimitive?.longOrNull ?: 0, f.text("platform"))
                }.filter { it.platform == null || it.platform == platform },
                licence = (driver["licence"] as? JsonObject)?.let { l ->
                    DriverLicence(l.text("name").orEmpty(), l.text("url"), l["acceptance"]?.jsonPrimitive?.booleanOrNull ?: false)
                },
            ).takeIf { it.files.isNotEmpty() }
        }

    /** The platform of the files of the drivers: `macos-aarch64`, `linux-x86_64`, `windows-x86_64`… */
    val platform: String by lazy {
        val os = System.getProperty("os.name").lowercase().let {
            when {
                "mac" in it -> "macos"
                "win" in it -> "windows"
                else -> "linux"
            }
        }
        val arch = System.getProperty("os.arch").lowercase().let { if (it == "aarch64" || it == "arm64") "aarch64" else "x86_64" }
        "$os-$arch"
    }

    private fun JsonObject.text(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    /** Where the driver of [vendor] comes from now. */
    fun status(vendor: JdbcVendor): DriverStatus {
        for (ref in vendor.drivers) {
            if (onClassPath(ref.className)) return DriverStatus.ClassPath(ref)
            customFiles(ref.className).takeIf { it.isNotEmpty() }?.let { return DriverStatus.Custom(ref, it) }
            ref.download?.let { manifests[it] }?.takeIf { isDownloaded(it) }?.let { return DriverStatus.Downloaded(ref, it) }
        }
        for (ref in vendor.drivers) {
            ref.download?.let { manifests[it] }?.let { return DriverStatus.Available(ref, it) }
        }
        return DriverStatus.Missing(vendor.drivers.firstOrNull())
    }

    /** Where each driver of [vendor] ([JdbcVendor.drivers]) comes from, or would. */
    fun statuses(vendor: JdbcVendor): List<DriverStatus> = vendor.drivers.map { ref ->
        val manifest = ref.download?.let { manifests[it] }
        when {
            onClassPath(ref.className) -> DriverStatus.ClassPath(ref)
            customFiles(ref.className).isNotEmpty() -> DriverStatus.Custom(ref, customFiles(ref.className))
            manifest != null && isDownloaded(manifest) -> DriverStatus.Downloaded(ref, manifest)
            manifest != null -> DriverStatus.Available(ref, manifest)
            else -> DriverStatus.Missing(ref)
        }
    }

    /** Whether a driver of [vendor] can be used now. */
    fun isAvailable(vendor: JdbcVendor): Boolean = vendor.drivers.any { ref -> runCatching { load(ref) }.getOrNull() != null }

    /** The first driver of [vendor] available ([JdbcVendor.drivers]), with its reference. */
    fun driver(vendor: JdbcVendor): Pair<Driver, DriverRef> {
        for (ref in vendor.drivers) load(ref)?.let { return it to ref }
        val missing = vendor.drivers.firstNotNullOfOrNull { ref -> ref.download?.let { manifests[it] } }
        throw DriverMissingException(vendor, missing)
    }

    /** The driver of the class [className]: on the class path, or among the files the user added for it. */
    fun forClass(className: String): Driver =
        load(DriverRef(className)) ?: throw SQLException("The driver $className is not available: add its files", "08001")

    private fun load(ref: DriverRef): Driver? {
        instances[ref.className]?.let { return it }
        val loader = when {
            onClassPath(ref.className) -> JdbcVendor::class.java.classLoader
            customFiles(ref.className).isNotEmpty() -> loader("custom|${ref.className}", customFiles(ref.className))
            else -> ref.download?.let { manifests[it] }?.takeIf { isDownloaded(it) }?.let { manifest ->
                loader("${manifest.id}|${manifest.version}", downloadedFiles(manifest))
            } ?: return null
        }
        val driver = instantiate(ref.className, loader)
        return instances.putIfAbsent(ref.className, driver) ?: driver
    }

    private fun onClassPath(className: String): Boolean =
        runCatching { Class.forName(className, false, JdbcVendor::class.java.classLoader) }.isSuccess

    /** A class loader of [files] alone, apart from the application (the platform's classes only). */
    private fun loader(key: String, files: List<File>): URLClassLoader = loaders.getOrPut(key) {
        URLClassLoader("jdbc-driver $key", files.map { it.toURI().toURL() }.toTypedArray(), ClassLoader.getPlatformClassLoader())
    }

    private fun instantiate(className: String, loader: ClassLoader): Driver {
        // The service of the driver, else its class
        ServiceLoader.load(Driver::class.java, loader).stream().map { it.type() }.filter { it.name == className }.findFirst().orElse(null)
            ?.let { return it.getDeclaredConstructor().newInstance() }
        return try {
            Class.forName(className, true, loader).getDeclaredConstructor().newInstance() as Driver
        } catch (e: ClassNotFoundException) {
            throw SQLException("The driver $className is not in its files", "08001", e)
        }
    }

    /** Runs [block] with the class loader of [driver] as the context class loader (drivers look up their services). */
    internal inline fun <T> withLoaderOf(driver: Driver, block: () -> T): T {
        val thread = Thread.currentThread()
        val previous = thread.contextClassLoader
        thread.contextClassLoader = driver.javaClass.classLoader ?: previous
        try {
            return block()
        } finally {
            thread.contextClassLoader = previous
        }
    }

    // The drivers downloaded

    private fun versionDirectory(manifest: DriverManifest): File = File(File(directory, manifest.id), manifest.version)

    private fun downloadedFiles(manifest: DriverManifest): List<File> = manifest.files.map { File(versionDirectory(manifest), it.name) }

    /** Whether all the files of [manifest] were downloaded and checked. */
    fun isDownloaded(manifest: DriverManifest): Boolean = File(versionDirectory(manifest), COMPLETE).isFile

    /** Whether the driver has no licence to accept, or the user accepted it. */
    fun isLicenceAccepted(manifest: DriverManifest): Boolean =
        manifest.licence?.acceptance != true || File(File(directory, manifest.id), ACCEPTED).isFile

    /** Records that the user accepted the licence of [manifest]. */
    fun acceptLicence(manifest: DriverManifest) {
        File(directory, manifest.id).apply { mkdirs() }.resolve(ACCEPTED).writeText("${manifest.licence?.name}\n")
    }

    /**
     * Downloads the files of [manifest] (once its licence is accepted), each checked against its SHA-256 and kept only
     * then; [progress] is given the bytes read and their total. A file whose hash differs fails it all.
     *
     * @throws CancellationException when [isCancelled] says so
     * @throws IOException when a file cannot be read, or is not the one of the manifest
     */
    fun download(manifest: DriverManifest, progress: (read: Long, total: Long) -> Unit = { _, _ -> }, isCancelled: () -> Boolean = { false }) {
        check(isLicenceAccepted(manifest)) { "The licence of ${manifest.title} is not accepted" }
        if (isDownloaded(manifest)) return
        synchronized(lock(manifest.id)) {
            if (isDownloaded(manifest)) return
            val target = versionDirectory(manifest).apply { mkdirs() }
            val client = HttpClient.newBuilder().proxy(ProxySelector.getDefault()).followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(30)).build()
            val total = manifest.size
            var read = 0L
            for (file in manifest.files) {
                val destination = File(target, file.name)
                if (destination.isFile && sha256(destination) == file.sha256) {
                    read += file.size
                    progress(read, total)
                    continue
                }
                val temporary = File(target, file.name + ".part")
                try {
                    val request = HttpRequest.newBuilder(URI(repository.trimEnd('/') + "/" + file.path)).timeout(Duration.ofMinutes(10)).GET().build()
                    val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
                    if (response.statusCode() != 200) {
                        response.body().close()
                        throw IOException("${file.path}: HTTP ${response.statusCode()} from $repository")
                    }
                    val digest = MessageDigest.getInstance("SHA-256")
                    response.body().use { input ->
                        temporary.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                if (isCancelled()) throw CancellationException("Download cancelled")
                                val n = input.read(buffer)
                                if (n < 0) break
                                output.write(buffer, 0, n)
                                digest.update(buffer, 0, n)
                                read += n
                                progress(read, total)
                            }
                        }
                    }
                    val hash = digest.digest().toHex()
                    if (hash != file.sha256) throw IOException("${file.name} is not the file of the manifest (SHA-256 $hash instead of ${file.sha256})")
                    Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (e: InterruptedException) {
                    throw CancellationException("Download interrupted").also { it.initCause(e) }
                } finally {
                    temporary.delete()
                }
            }
            File(target, COMPLETE).writeText(manifest.files.joinToString("\n") { "${it.sha256}  ${it.name}" } + "\n")
        }
    }

    /** Removes the files of [manifest]: the driver is downloaded again when needed. */
    fun remove(manifest: DriverManifest) {
        forget(manifest.id)
        versionDirectory(manifest).deleteRecursively()
    }

    // The drivers added by the user

    private fun customDirectory(className: String): File =
        File(File(directory, "custom"), className.replace(Regex("[^A-Za-z0-9._-]"), "_"))

    /** The files the user added for the driver [className]. */
    fun customFiles(className: String): List<File> {
        if (className.isBlank()) return emptyList()
        return customDirectory(className).listFiles { f -> f.isFile && f.name.endsWith(".jar", ignoreCase = true) }?.sortedBy { it.name }.orEmpty()
    }

    /** Copies [files] (jars) as the driver [className], for a driver not downloadable or a computer offline. */
    fun addFiles(className: String, files: List<File>) {
        val target = customDirectory(className).apply { mkdirs() }
        for (file in files) file.copyTo(File(target, file.name), overwrite = true)
        forget(className)
    }

    /** Deletes the files that the user added for the driver [className]. */
    fun removeFiles(className: String) {
        forget(className)
        customDirectory(className).deleteRecursively()
    }

    /** Forgets the driver loaded for [key] (a class, or the id of a driver), whose files change. */
    private fun forget(key: String) {
        instances.keys.filter { it == key }.forEach { instances.remove(it) }
        loaders.keys.filter { it.startsWith("$key|") || it == "custom|$key" }.forEach { loaders.remove(it)?.close() }
        // The classes of a downloaded driver go by its id: forget them all
        if (manifests.containsKey(key)) instances.clear()
    }

    private val locks = ConcurrentHashMap<String, Any>()

    private fun lock(id: String): Any = locks.getOrPut(id) { Any() }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    /** Where the vendor modules describe their drivers, on the class path. */
    const val MANIFESTS = "META-INF/molap-jdbc/drivers.json"
    private const val COMPLETE = ".complete"
    private const val ACCEPTED = "licence-accepted"
}

/**
 * No driver of [vendor] is available; [manifest] is the one to download, if any.
 *
 * @author Luc Girardin
 */
class DriverMissingException(val vendor: JdbcVendor, val manifest: DriverManifest?) :
    SQLException(
        if (manifest != null) "The driver of ${vendor.title} is not downloaded yet" else "The driver of ${vendor.title} is not available: add its files",
        "08001",
    )
