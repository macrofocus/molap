/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.embedded

import com.sun.net.httpserver.HttpServer
import org.junit.Assume.assumeTrue
import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.DatabaseSource
import org.molap.jdbc.DriverMissingException
import org.molap.jdbc.DriverStatus
import org.molap.jdbc.JdbcConnections
import org.molap.jdbc.JdbcDrivers
import org.molap.jdbc.JdbcVendors
import org.molap.jdbc.read
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * The drivers downloaded on demand: HSQLDB, not on the class path of the tests, served by a
 * repository on 127.0.0.1, downloaded, checked, loaded apart and connected to; a file of another hash refused; a licence
 * to accept; the files added by the user. With -Ddrivers.network=true, the drivers of the manifests from Maven Central.
 */
class DriverDownloadTest {
    private val folder = Files.createTempDirectory("drivers").toFile()
    private val jar = File(System.getProperty("test.driver.jar"))
    private var served = jar.readBytes()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            if (exchange.requestURI.path.endsWith("/hsqldb-2.7.4.jar")) {
                exchange.sendResponseHeaders(200, served.size.toLong())
                exchange.responseBody.use { it.write(served) }
            } else {
                exchange.sendResponseHeaders(404, -1)
                exchange.close()
            }
        }
        start()
    }
    private val previousDirectory = JdbcDrivers.directory
    private val previousRepository = JdbcDrivers.repository

    @BeforeTest
    fun setUp() {
        JdbcDrivers.directory = folder
        JdbcDrivers.repository = "http://127.0.0.1:${server.address.port}/maven2/"
    }

    @AfterTest
    fun tearDown() {
        server.stop(0)
        JdbcDrivers.directory = previousDirectory
        JdbcDrivers.repository = previousRepository
        folder.deleteRecursively()
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun manifest(sha256: String = sha256(jar.readBytes()), acceptance: Boolean = false) = """
        {"drivers": [{"id": "hsqldb", "title": "HSQLDB", "version": "2.7.4",
          "licence": {"name": "BSD", "url": "https://hsqldb.org/web/hsqlLicense.html", "acceptance": $acceptance},
          "files": [{"path": "org/hsqldb/hsqldb/2.7.4/hsqldb-2.7.4.jar", "sha256": "$sha256", "size": ${jar.length()}}]}]}
    """.trimIndent()

    @Test
    fun downloadCheckLoadAndConnect() {
        assertFailsWith<ClassNotFoundException> { Class.forName("org.hsqldb.jdbc.JDBCDriver") }
        JdbcDrivers.register(manifest())
        val vendor = JdbcVendors["hsqldb"]!!
        val manifest = JdbcDrivers.manifests.getValue("hsqldb")
        assertIs<DriverStatus.Available>(JdbcDrivers.status(vendor))
        assertFailsWith<DriverMissingException> { JdbcConnections.connect("jdbc:hsqldb:mem:missing") }

        val progress = ArrayList<Long>()
        JdbcDrivers.download(manifest, progress = { read, _ -> progress += read })
        assertEquals(jar.length(), progress.last())
        assertIs<DriverStatus.Downloaded>(JdbcDrivers.status(vendor))
        assertTrue(File(folder, "hsqldb/2.7.4/hsqldb-2.7.4.jar").isFile)

        JdbcConnections.connect("jdbc:hsqldb:mem:downloaded").use { database ->
            // Loaded apart from the application
            assertNotSame(JdbcVendors::class.java.classLoader, database.connection.javaClass.classLoader)
            assertEquals("hsqldb", database.vendor?.id)
            val frame = database.read(DatabaseSource.Query("SELECT 1 + 1 AS two FROM (VALUES(0))")).frame
            assertEquals(2L, (frame.getValueAt(0, "TWO") as Number).toLong())
        }
        JdbcDrivers.remove(manifest)
        assertIs<DriverStatus.Available>(JdbcDrivers.status(vendor))
    }

    @Test
    fun aFileOfAnotherHashIsRefused() {
        JdbcDrivers.register(manifest())
        val manifest = JdbcDrivers.manifests.getValue("hsqldb")
        served = jar.readBytes().copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertFailsWith<IOException> { JdbcDrivers.download(manifest) }
        assertFalse(JdbcDrivers.isDownloaded(manifest))
        assertEquals(emptyList(), File(folder, "hsqldb/2.7.4").listFiles()?.map { it.name }.orEmpty())
    }

    @Test
    fun licenceAcceptedFirst() {
        JdbcDrivers.register(manifest(acceptance = true))
        val manifest = JdbcDrivers.manifests.getValue("hsqldb")
        assertFalse(JdbcDrivers.isLicenceAccepted(manifest))
        assertFailsWith<IllegalStateException> { JdbcDrivers.download(manifest) }
        JdbcDrivers.acceptLicence(manifest)
        JdbcDrivers.download(manifest)
        assertTrue(JdbcDrivers.isDownloaded(manifest))
        JdbcDrivers.remove(manifest)
    }

    @Test
    fun filesAddedByTheUser() {
        val vendor = JdbcVendors["hsqldb"]!!
        JdbcDrivers.addFiles("org.hsqldb.jdbc.JDBCDriver", listOf(jar))
        assertIs<DriverStatus.Custom>(JdbcDrivers.status(vendor))
        JdbcConnections.connect("jdbc:hsqldb:mem:added").close()
        // An Other database: its driver by its class
        val settings = ConnectionSettings("other", url = "jdbc:hsqldb:mem:other", driverClass = "org.hsqldb.jdbc.JDBCDriver")
        JdbcConnections.connect(settings, null).close()
        JdbcDrivers.removeFiles("org.hsqldb.jdbc.JDBCDriver")
    }

    @Test
    fun connectorJPreferredOnceDownloaded() {
        val mysql = JdbcVendors["mysql"]!!
        // Not downloaded: the bundled driver of MariaDB
        val status = JdbcDrivers.status(mysql)
        assertIs<DriverStatus.ClassPath>(status)
        assertEquals("org.mariadb.jdbc.Driver", status.ref?.className)
        assertTrue(JdbcDrivers.manifests.containsKey("mysql-connector-j"))
    }

    /** The drivers of the manifests of the modules, from Maven Central. */
    @Test
    fun fromMavenCentral() {
        assumeTrue("-Ddrivers.network=true", System.getProperty("drivers.network") == "true")
        JdbcDrivers.repository = "https://repo1.maven.org/maven2/"
        for (id in listOf("hsqldb", "derby")) JdbcDrivers.download(JdbcDrivers.manifests.getValue(id))
        JdbcConnections.connect("jdbc:hsqldb:mem:central").close()
        assertTrue(JdbcDrivers.isAvailable(JdbcVendors["derby"]!!))
        if (System.getProperty("drivers.duckdb") == "true") {
            JdbcDrivers.download(JdbcDrivers.manifests.getValue("duckdb"))
            JdbcConnections.connect("jdbc:duckdb:").use { database ->
                assertEquals(42L, database.read(DatabaseSource.Query("SELECT 42::BIGINT AS answer")).frame.getValueAt(0, "answer"))
            }
        }
    }
}
