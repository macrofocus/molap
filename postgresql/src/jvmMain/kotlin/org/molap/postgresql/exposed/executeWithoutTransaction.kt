/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.postgresql.exposed

import org.jetbrains.exposed.v1.jdbc.Database

/** Runs the [sql] statement outside of a transaction, as some need it (VACUUM, CREATE DATABASE…). */
fun Database.executeWithoutTransaction(sql: String) {
    // Get a raw JDBC connection from the Exposed Database
    connector().let { connection ->
        connection.autoCommit = true // Ensure auto-commit mode is enabled
        connection.prepareStatement(sql, false).executeUpdate()
    }
}