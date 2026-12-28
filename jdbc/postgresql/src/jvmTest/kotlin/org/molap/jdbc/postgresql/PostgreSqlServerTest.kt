/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.postgresql

import kotlinx.datetime.LocalDate
import org.junit.Assume.assumeTrue
import org.molap.jdbc.Catalog
import org.molap.jdbc.DatabaseSource
import org.molap.jdbc.JdbcConnections
import org.molap.jdbc.Login
import org.molap.jdbc.read
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * A PostgreSQL server, given by `-Dpostgresql.url=jdbc:postgresql://localhost:5432/postgres` (and `postgresql.user`,
 * `postgresql.password` when it asks for them); skipped otherwise. Queries only: the connections are read-only.
 */
@OptIn(ExperimentalTime::class)
class PostgreSqlServerTest {
    private val url: String? = System.getProperty("postgresql.url")?.takeIf { it.isNotBlank() }
    private val login: Login? = System.getProperty("postgresql.user")?.takeIf { it.isNotBlank() }?.let { Login(it, System.getProperty("postgresql.password").orEmpty()) }

    @Test
    fun typesStreamingAndLimit() {
        assumeTrue("No PostgreSQL server", url != null)
        JdbcConnections.connect(url!!, login).use { database ->
            assertEquals("postgresql", database.vendor?.id)
            assertTrue(database.connection.isReadOnly)
            val sql = """
                SELECT i AS n, 10000000000::bigint AS big, 1.50::numeric(10,2) AS price, 12::numeric(9,0) AS whole, true AS flag,
                       date '2020-01-15' AS day, timestamp '2024-05-01 12:00:00' AS local, timestamptz '2024-05-01 12:00:00+02' AS zoned,
                       'x'::text AS label, '\x0102'::bytea AS raw, 2.5::float8 AS ratio, '00000000-0000-0000-0000-000000000001'::uuid AS id
                FROM generate_series(1, 2500) AS i
            """.trimIndent()
            val progress = ArrayList<Int>()
            val read = database.read(DatabaseSource.Query(sql), limit = 2200, fetchSize = 500, progress = { progress += it })
            assertTrue(read.truncated)
            val frame = read.frame
            assertEquals(2200, frame.rowCount)
            assertEquals(listOf(500, 1000, 1500, 2000, 2200), progress)
            assertEquals(Int::class, frame.getColumnClass("n"))
            assertEquals(Long::class, frame.getColumnClass("big"))
            assertEquals(Double::class, frame.getColumnClass("price"))
            assertEquals(Int::class, frame.getColumnClass("whole"))
            assertEquals(1.5, frame.getValueAt(0, "price"))
            assertEquals(true, frame.getValueAt(0, "flag"))
            assertEquals(LocalDate(2020, 1, 15), frame.getValueAt(0, "day"))
            assertEquals(Instant.parse("2024-05-01T12:00:00Z"), frame.getValueAt(0, "local"))
            assertEquals(Instant.parse("2024-05-01T10:00:00Z"), frame.getValueAt(0, "zoned"))
            assertContentEquals(byteArrayOf(1, 2), frame.getValueAt(0, "raw") as ByteArray)
            assertEquals("00000000-0000-0000-0000-000000000001", frame.getValueAt(0, "id"))
            // After a read streamed in a transaction, the connection is back to autocommit
            assertTrue(database.connection.autoCommit)
        }
    }

    @Test
    fun catalog() {
        assumeTrue("No PostgreSQL server", url != null)
        JdbcConnections.connect(url!!, login).use { database ->
            val catalog = Catalog(database)
            assertTrue(catalog.schemas().none { it == "pg_catalog" || it == "information_schema" })
            assertTrue(catalog.tables(views = true).none { it.schema == "pg_catalog" })
        }
    }
}
