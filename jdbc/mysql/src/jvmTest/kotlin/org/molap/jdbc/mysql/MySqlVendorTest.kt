/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.mysql

import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcConnections
import org.molap.jdbc.JdbcDrivers
import org.molap.jdbc.JdbcVendors
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MySqlVendorTest {
    @Test
    fun vendors() {
        val mysql = JdbcVendors["mysql"]!!
        val mariadb = JdbcVendors["mariadb"]!!
        assertSame(mysql, JdbcVendors.forUrl("jdbc:mysql://db/x"))
        assertSame(mariadb, JdbcVendors.forUrl("jdbc:mariadb://db/x"))
        assertSame(mysql, JdbcVendors.forProduct("MySQL"))
        assertSame(mariadb, JdbcVendors.forProduct("MariaDB"))
        assertTrue(JdbcDrivers.isAvailable(mysql))
        assertEquals("jdbc:mysql://[::1]:3306/shop", JdbcConnections.url(ConnectionSettings("mysql", host = "::1", database = "shop")))
        // Read with the driver of MariaDB
        assertEquals("jdbc:mariadb://db:3306/shop", mysql.driverUrl("jdbc:mysql://db:3306/shop"))
        assertTrue(mysql.dialect.catalogsAreSchemas)
        assertTrue(mysql.isLoginError(SQLException("Access denied for user", "HY000", 1045)))
    }
}
