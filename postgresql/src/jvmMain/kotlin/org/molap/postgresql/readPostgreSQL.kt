/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.postgresql

import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.molap.dataframe.DataFrame
import org.molap.jdbc.JdbcConnections
import org.molap.jdbc.Login
import org.molap.jdbc.SqlLoader
import org.molap.jdbc.read

/**
 * The result of [query] on the PostgreSQL (PostGIS) database of [url], read with org.molap.jdbc: the values as the
 * readers of files give them (Int, Long, Double, Boolean, String, ByteArray, Instant for timestamps, those without a
 * time zone as in UTC, kotlinx.datetime LocalDate and LocalTime, KTS geometries with their SRID).
 */
fun DataFrame.Companion.readPostgreSQL(url : String, query : String, username : String? = null, password : String? = null): DataFrame<Int, String, Any?> =
    readPostgreSQL(url, SqlLoader.SqlStatement(query, emptyList()), username, password)

/** [statement] with its parameters bound (SqlLoader.prepareSqlFile), never pasted into the SQL. */
fun DataFrame.Companion.readPostgreSQL(url : String, statement : SqlLoader.SqlStatement, username : String? = null, password : String? = null): DataFrame<Int, String, Any?> {
    val login = username?.let { Login(it, password.orEmpty()) }
    return JdbcConnections.connect(postgreSqlUrl(url), login).use { database ->
        database.connection.prepareStatement(statement.sql).use { pst ->
            SqlLoader.bind(pst, statement.parameters, untypedStrings = true)
            pst.executeQuery().use { rs -> database.read(pst, rs).frame }
        }
    }
}

/** The URL of PostGIS's wrapper driver (`jdbc:postgresql_postGIS:`, as the services are configured) as PostgreSQL's. */
internal fun postgreSqlUrl(url: String): String =
    Regex("^jdbc:postgresql_postGIS(LW)?:", RegexOption.IGNORE_CASE).replace(url.trim(), "jdbc:postgresql:")

/** The names of the columns of a table. */
fun getTableColumns(tableName: String): List<String> {
    return transaction {
        val columns = mutableListOf<String>()

        connection.prepareStatement("SELECT * FROM $tableName LIMIT 1", false).let { statement ->
            val resultSet = statement.executeQuery()
            val metaData = resultSet.result.metaData
            for (i in 1..metaData.columnCount) {
                columns.add(metaData.getColumnName(i))
            }
        }

        columns
    }
}

/** All the rows of a table, each as a map of its values by the names of the columns. */
fun queryTableDynamically(tableName: String): List<Map<String, Any?>> {
    return transaction {
        val columns = getTableColumns(tableName)
        val query = "SELECT * FROM $tableName"
        val result = mutableListOf<Map<String, Any?>>()

        exec(query) { rs ->
            while (rs.next()) {
                val row = columns.associateWith { column ->
                    rs.getObject(column)
                }
                result.add(row)
            }
        }
        result
    }
}
