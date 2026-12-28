/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.sqlite

import kotlinx.datetime.LocalDate
import org.molap.jdbc.Catalog
import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.DatabaseSource
import org.molap.jdbc.JdbcConnections
import org.molap.jdbc.JdbcVendors
import org.molap.jdbc.read
import java.io.File
import java.sql.DriverManager
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** SQLite files: read by the affinities of their columns, read-only, never created. */
@OptIn(ExperimentalTime::class)
class SqliteReadTest {
    private fun file(): File {
        val file = File.createTempFile("molap-jdbc", ".sqlite").also { it.deleteOnExit() }
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { connection ->
            connection.createStatement().use { s ->
                s.execute("CREATE TABLE item (id INTEGER PRIMARY KEY, name TEXT, price REAL, amount NUMERIC, born DATE, seen DATETIME, flag BOOLEAN, raw BLOB, anything)")
                s.execute("INSERT INTO item VALUES (1, 'a', 1.5, 3, '2020-02-29', '2024-05-01 12:00:00', 1, X'01', 7)")
                s.execute("INSERT INTO item VALUES (2, 'b', NULL, 2.5, '2021-01-01', 1714564800000, 0, NULL, 8)")
            }
        }
        return file
    }

    @Test
    fun vendor() {
        val sqlite = JdbcVendors["sqlite"]!!
        assertSame(sqlite, JdbcVendors.forFile("Chinook.sqlite3"))
        assertSame(sqlite, JdbcVendors.forUrl("jdbc:sqlite:/tmp/x.db"))
        assertEquals("jdbc:sqlite:" + File("/tmp/x.db").absolutePath, JdbcConnections.url(ConnectionSettings("sqlite", file = "/tmp/x.db")))
    }

    @Test
    fun readByAffinity() {
        val file = file()
        JdbcConnections.connect(JdbcConnections.url(ConnectionSettings("sqlite", file = file.path))).use { database ->
            val table = Catalog(database).tables().single()
            assertEquals("item", table.name)
            val frame = database.read(DatabaseSource.Table(table)).frame
            assertEquals(Long::class, frame.getColumnClass("id"))
            assertEquals(String::class, frame.getColumnClass("name"))
            assertEquals(Double::class, frame.getColumnClass("price"))
            // NUMERIC affinity: integers and reals, widened
            assertEquals(Double::class, frame.getColumnClass("amount"))
            assertEquals(2.5, frame.getValueAt(1, "amount"))
            assertEquals(LocalDate::class, frame.getColumnClass("born"))
            assertEquals(LocalDate(2020, 2, 29), frame.getValueAt(0, "born"))
            // As a text, and as milliseconds (the default of the driver)
            assertEquals(Instant.parse("2024-05-01T12:00:00Z"), frame.getValueAt(0, "seen"))
            assertEquals(Instant.parse("2024-05-01T12:00:00Z"), frame.getValueAt(1, "seen"))
            assertEquals(true, frame.getValueAt(0, "flag"))
            assertEquals(false, frame.getValueAt(1, "flag"))
            assertEquals(Long::class, frame.getColumnClass("anything"))
        }
    }

    @Test
    fun readOnly() {
        val file = file()
        JdbcConnections.connect("jdbc:sqlite:${file.path}").use { database ->
            assertFailsWith<SQLException> { database.connection.createStatement().use { it.execute("DELETE FROM item") } }
        }
        val missing = File(file.parentFile, "missing-${System.nanoTime()}.sqlite")
        assertFailsWith<SQLException> { JdbcConnections.connect("jdbc:sqlite:${missing.path}") }
        assertFalse(missing.exists())
        assertTrue(Catalog(JdbcConnections.connect("jdbc:sqlite:${file.path}")).tables().isNotEmpty())
    }
}
