/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.embedded

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import org.molap.jdbc.Catalog
import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.DatabaseConnection
import org.molap.jdbc.DatabaseSource
import org.molap.jdbc.JdbcConnections
import org.molap.jdbc.JdbcVendors
import org.molap.jdbc.Login
import org.molap.jdbc.LoginRequest
import org.molap.jdbc.read
import java.io.File
import java.sql.DriverManager
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** The core of molap-jdbc on H2: the vendors, connections and their logins, the catalog, and the reading of rows. */
@OptIn(ExperimentalTime::class)
class H2ReadTest {
    private fun database(name: String): String {
        val url = "jdbc:h2:mem:$name;DB_CLOSE_DELAY=-1"
        DriverManager.getConnection(url).use { connection ->
            connection.createStatement().use { s ->
                s.execute("CREATE SCHEMA shop")
                s.execute(
                    "CREATE TABLE shop.customer (id INTEGER PRIMARY KEY, name VARCHAR(50) NOT NULL, big BIGINT, price DECIMAL(10,2), " +
                        "count18 NUMERIC(18,0), vip BOOLEAN, since DATE, opens TIME, seen TIMESTAMP, zoned TIMESTAMP WITH TIME ZONE, photo VARBINARY(10))"
                )
                s.execute("COMMENT ON TABLE shop.customer IS 'The customers'")
                s.execute("CREATE TABLE shop.orders (id INTEGER PRIMARY KEY, customer INTEGER REFERENCES shop.customer(id), quantity INTEGER)")
                s.execute("CREATE VIEW shop.big_orders AS SELECT * FROM shop.orders WHERE quantity > 10")
                s.execute(
                    "INSERT INTO shop.customer VALUES " +
                        "(1, 'Ada', 10000000000, 9.50, 123456789012, TRUE, DATE '2020-01-15', TIME '08:30:00', TIMESTAMP '2024-05-01 12:00:00', " +
                        "TIMESTAMP WITH TIME ZONE '2024-05-01 12:00:00+02:00', X'0102'), " +
                        "(2, 'Bob', NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL)"
                )
                s.execute("INSERT INTO shop.orders SELECT x, 1 + MOD(x, 2), x FROM SYSTEM_RANGE(1, 2500)")
            }
        }
        return url
    }

    @Test
    fun vendors() {
        val h2 = JdbcVendors["h2"]!!
        assertSame(h2, JdbcVendors.forUrl("jdbc:h2:mem:x"))
        assertSame(h2, JdbcVendors.forProduct("H2"))
        assertSame(h2, JdbcVendors.forFile("data.mv.db"))
        assertEquals("jdbc:h2:tcp://db.example.com:9092/sales", JdbcConnections.url(ConnectionSettings("h2", host = "db.example.com", database = "sales")))
        val file = File("/tmp/sales.mv.db")
        assertEquals("jdbc:h2:file:" + File("/tmp/sales").absolutePath + ";IFEXISTS=TRUE", JdbcConnections.url(ConnectionSettings("h2", file = file.path)))
        assertEquals("jdbc:h2:mem:typed", JdbcConnections.url(ConnectionSettings("h2", host = "ignored", url = "jdbc:h2:mem:typed")))
    }

    @Test
    fun readTable() {
        val url = database("table")
        JdbcConnections.connect(url).use { database ->
            assertEquals("h2", database.vendor?.id)
            val catalog = Catalog(database)
            val customer = catalog.tables().single { it.name == "CUSTOMER" }
            val read = database.read(DatabaseSource.Table(customer))
            assertFalse(read.truncated)
            val frame = read.frame
            assertEquals(2, frame.rowCount)
            fun type(column: String) = frame.getColumnClass(column)
            assertEquals(Int::class, type("ID"))
            assertEquals(String::class, type("NAME"))
            assertEquals(Long::class, type("BIG"))
            assertEquals(Double::class, type("PRICE"))
            assertEquals(Long::class, type("COUNT18"))
            assertEquals(Boolean::class, type("VIP"))
            assertEquals(LocalDate::class, type("SINCE"))
            assertEquals(LocalTime::class, type("OPENS"))
            assertEquals(Instant::class, type("SEEN"))
            assertEquals(Instant::class, type("ZONED"))
            assertEquals(ByteArray::class, type("PHOTO"))

            assertEquals(1, frame.getValueAt(0, "ID"))
            assertEquals("Ada", frame.getValueAt(0, "NAME"))
            assertEquals(10_000_000_000L, frame.getValueAt(0, "BIG"))
            assertEquals(9.5, frame.getValueAt(0, "PRICE"))
            assertEquals(123_456_789_012L, frame.getValueAt(0, "COUNT18"))
            assertEquals(true, frame.getValueAt(0, "VIP"))
            assertEquals(LocalDate(2020, 1, 15), frame.getValueAt(0, "SINCE"))
            assertEquals(LocalTime(8, 30), frame.getValueAt(0, "OPENS"))
            // Without a time zone: as in UTC
            assertEquals(Instant.parse("2024-05-01T12:00:00Z"), frame.getValueAt(0, "SEEN"))
            assertEquals(Instant.parse("2024-05-01T10:00:00Z"), frame.getValueAt(0, "ZONED"))
            assertContentEquals(byteArrayOf(1, 2), frame.getValueAt(0, "PHOTO") as ByteArray)
            for (column in frame.columns()) if (column != "ID" && column != "NAME") assertNull(frame.getValueAt(1, column), column)
        }
    }

    @Test
    fun readQueryWithLimitAndProgress() {
        val url = database("limit")
        JdbcConnections.connect(url).use { database ->
            val progress = ArrayList<Int>()
            val read = database.read(
                DatabaseSource.Query("SELECT o.id, o.quantity, c.name, c.id FROM shop.orders o JOIN shop.customer c ON c.id = o.customer ORDER BY o.id;"),
                limit = 2200,
                fetchSize = 500,
                progress = { progress += it },
            )
            assertTrue(read.truncated)
            assertEquals(2200, read.frame.rowCount)
            // The second ID made unique
            assertEquals(listOf("ID", "QUANTITY", "NAME", "ID (2)"), read.frame.columns().toList())
            assertEquals(listOf(500, 1000, 1500, 2000, 2200), progress)
            assertEquals(2200, read.frame.getValueAt(2199, "QUANTITY"))

            val all = database.read(DatabaseSource.Query("SELECT * FROM shop.orders"), limit = 2500)
            assertFalse(all.truncated)
            assertEquals(2500, all.frame.rowCount)

            // Expressions of no declared type keep the class of their values
            val counted = database.read(DatabaseSource.Query("SELECT COUNT(*) AS n, MAX(name) AS m FROM shop.customer"))
            assertEquals(2L, counted.frame.getValueAt(0, "N"))
        }
    }

    @Test
    fun cancel() {
        val url = database("cancel")
        JdbcConnections.connect(url).use { database ->
            var rows = 0
            assertFailsWith<CancellationException> {
                database.read(DatabaseSource.Query("SELECT * FROM shop.orders"), fetchSize = 100, progress = { rows = it }, isCancelled = { rows >= 300 })
            }
        }
    }

    @Test
    fun catalog() {
        val url = database("catalog")
        JdbcConnections.connect(url).use { database ->
            val catalog = Catalog(database)
            assertTrue("SHOP" in catalog.schemas())
            assertFalse(catalog.schemas().any { it.equals("INFORMATION_SCHEMA", ignoreCase = true) })
            val tables = catalog.tables()
            assertEquals(setOf("CUSTOMER", "ORDERS"), tables.map { it.name }.toSet())
            assertEquals(setOf("CUSTOMER", "ORDERS", "BIG_ORDERS"), catalog.tables(views = true).map { it.name }.toSet())
            val customer = tables.single { it.name == "CUSTOMER" }
            assertEquals("The customers", customer.remarks)
            assertEquals("\"SHOP\".\"CUSTOMER\"", catalog.sql(customer))
            val columns = catalog.columns(tables)
            assertEquals(listOf("ID", "NAME", "BIG"), columns.getValue(customer).take(3).map { it.name })
            assertFalse(columns.getValue(customer)[1].nullable)
            assertEquals(listOf("ID"), catalog.primaryKey(customer))
            val orders = tables.single { it.name == "ORDERS" }
            val key = catalog.foreignKeys(orders).single()
            assertEquals(listOf("CUSTOMER"), key.columns)
            assertEquals("CUSTOMER", key.referenced.name)
            assertEquals(listOf("ID"), key.referencedColumns)
        }
    }

    @Test
    fun loginAskedUntilAccepted() {
        val url = "jdbc:h2:mem:login;DB_CLOSE_DELAY=-1"
        // The first connection creates the database with its user
        DriverManager.getConnection(url, "ada", "secret").close()
        val asked = ArrayList<LoginRequest>()
        val answers = ArrayDeque(listOf(Login("ada", "wrong"), Login("ada", "secret")))
        JdbcConnections.connect(url, login = null) { request -> asked += request; answers.removeFirstOrNull() }.use { database: DatabaseConnection ->
            assertTrue(database.connection.isValid(1))
        }
        assertEquals(2, asked.size)
        assertNull(asked[0].previous)
        assertEquals("wrong", asked[1].previous?.password)
        assertFailsWith<CancellationException> { JdbcConnections.connect(url, Login("ada", "wrong")) { null } }
    }
}
