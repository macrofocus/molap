/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.postgresql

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

class PostgreSqlVendorTest {
    @Test
    fun vendor() {
        val vendor = JdbcVendors["postgresql"]!!
        assertSame(vendor, JdbcVendors.forUrl("jdbc:postgresql://db/x"))
        assertSame(vendor, JdbcVendors.forProduct("PostgreSQL"))
        assertTrue(JdbcDrivers.isAvailable(vendor))
        assertEquals("jdbc:postgresql://db.example.com:5432/analytics", JdbcConnections.url(ConnectionSettings("postgresql", host = "db.example.com", database = "analytics")))
        assertTrue(vendor.dialect.streamsInTransaction)
        assertTrue(vendor.dialect.isSystem("pg_toast_temp_1", "x"))
        assertFalse(vendor.dialect.isSystem("public", "x"))
        // invalid_password
        assertTrue(vendor.isLoginError(SQLException("password authentication failed", "28P01")))
    }
}
