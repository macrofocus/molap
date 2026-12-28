/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.sqlserver

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcConnections
import org.molap.jdbc.JdbcDrivers
import org.molap.jdbc.JdbcVendors
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SqlServerVendorTest {
    @Test
    fun vendor() {
        val vendor = JdbcVendors["sqlserver"]!!
        assertSame(vendor, JdbcVendors.forProduct("Microsoft SQL Server"))
        assertSame(vendor, JdbcVendors.forUrl("jdbc:sqlserver://db:1433;databaseName=x"))
        assertTrue(JdbcDrivers.isAvailable(vendor))
        assertEquals(
            "jdbc:sqlserver://localhost:1433;databaseName=AdventureWorks;trustServerCertificate=true",
            JdbcConnections.url(ConnectionSettings("sqlserver", host = "localhost", database = "AdventureWorks")),
        )
        assertEquals("jdbc:sqlserver://db.example.com:1500;databaseName=sales", JdbcConnections.url(ConnectionSettings("sqlserver", host = "db.example.com", port = 1500, database = "sales")))
        assertEquals("COUNT_BIG(*)", vendor.dialect.count("*"))
        assertTrue(vendor.isLoginError(SQLException("Login failed for user 'sa'.", "S0001", 18456)))
        assertFalse(vendor.isLoginError(SQLException("Invalid object name", "S0002", 208)))
    }
}
