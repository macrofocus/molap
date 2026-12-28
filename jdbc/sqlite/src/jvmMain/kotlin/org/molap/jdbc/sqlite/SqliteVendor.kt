/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc.sqlite

import org.molap.jdbc.ColumnReader
import org.molap.jdbc.ColumnReaders
import org.molap.jdbc.ConnectionSettings
import org.molap.jdbc.JdbcVendor
import org.molap.jdbc.SqlDialect
import org.molap.jdbc.VendorKind
import java.io.File
import java.sql.ResultSetMetaData
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * SQLite database files, opened read-only. The types of their columns are affinities of the declared types (any value
 * may be stored in any column): the columns are read by those affinities, dates stored as texts or as milliseconds.
 * The driver (12 MB, with its native libraries) downloaded, unless an application bundles it.
 *
 * @author Luc Girardin
 */
@OptIn(ExperimentalTime::class)
class SqliteVendor : JdbcVendor {
    override val id = "sqlite"
    override val title = "SQLite"
    override val family = "sqlite"
    override val driverClass = "org.sqlite.JDBC"
    override val driverDownload = "sqlite"
    override val urlPrefixes = listOf("jdbc:sqlite:")
    override val productNames = listOf("sqlite")
    override val kind = VendorKind.File
    override val fileExtensions = listOf("sqlite", "sqlite3", "db")
    override val dialect: SqlDialect = SqliteDialect

    override fun url(settings: ConnectionSettings): String =
        settings.url?.takeIf { it.isNotBlank() } ?: ("jdbc:sqlite:" + File(settings.file ?: settings.database).absolutePath)

    // SQLITE_OPEN_READONLY: never created when missing, never written
    override fun connectionProperties(): Map<String, String> = mapOf("open_mode" to "1")

    override fun reader(metaData: ResultSetMetaData, column: Int): ColumnReader {
        val name = runCatching { metaData.getColumnTypeName(column) }.getOrNull().orEmpty().lowercase()
        return when {
            // GeoPackage and SpatiaLite: before the affinities ("point" has "int")
            ColumnReaders.isGeometry(name) -> ColumnReaders.GEOMETRY
            "int" in name -> ColumnReaders.LONG
            "char" in name || "clob" in name || "text" in name -> ColumnReaders.STRING
            "blob" in name -> ColumnReaders.BYTES
            "real" in name || "floa" in name || "doub" in name -> ColumnReaders.DOUBLE
            "timestamp" in name || "datetime" in name -> ColumnReader.of(Instant::class) { rs, i -> ColumnReaders.instant(rs.getObject(i), zoned = false) }
            "date" in name -> ColumnReader.of(kotlinx.datetime.LocalDate::class) { rs, i -> ColumnReaders.date(rs.getObject(i)) }
            "time" in name -> ColumnReader.of(kotlinx.datetime.LocalTime::class) { rs, i -> ColumnReaders.time(rs.getObject(i)) }
            "bool" in name -> ColumnReaders.BOOLEAN
            // NUMERIC affinity, and the expressions of no declared type: as stored
            else -> ColumnReaders.ANY
        }
    }
}

/**
 * The SQL of SQLite, whose columns have a type affinity rather than a type, and which has no schemas.
 *
 * @author Luc Girardin
 */
object SqliteDialect : SqlDialect("sqlite") {
    override val typesByAffinity: Boolean get() = true
    override val systemSchemas: Set<String> = emptySet()

    override fun isSystem(schema: String?, name: String): Boolean = name.startsWith("sqlite_")

    override fun mean(expression: String): String = "AVG($expression)"

    override fun textLength(expression: String): String = "LENGTH($expression)"

    override fun binaryLength(expression: String): String = "LENGTH($expression)"
}
