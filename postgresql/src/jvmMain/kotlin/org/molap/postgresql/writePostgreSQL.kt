/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.postgresql

import org.molap.units.Quantity
import kotlinx.datetime.*
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.core.between
import org.jetbrains.exposed.v1.datetime.KotlinInstantColumnType
import org.jetbrains.exposed.v1.datetime.KotlinLocalDateTimeColumnType
import org.jetbrains.exposed.v1.datetime.datetime
import org.jetbrains.exposed.v1.datetime.timestamp
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.vendors.currentDialectMetadata
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.geom.LineString
import org.macrofocus.kts.geom.Point
import org.macrofocus.kts.geom.Polygon
import org.molap.dataframe.DataFrame
import org.molap.datetime.DateTimeTz
import org.molap.postgresql.exposed.geometry
import java.time.DateTimeException
import java.time.ZoneOffset
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlin.time.toJavaInstant
import kotlin.time.toKotlinInstant

/**
 * Writes the data frame as a table: one of this name is replaced the first time, and added to afterwards. An error is
 * printed, not thrown.
 */
fun <R,C,V> DataFrame<R, C, V>.writePostgreSQL(database : Database, tableName: String) {
    try {
        val table = recreateTable(database, tableName, this)
        insertIntoDynamicTable(database, table, this)
    } catch (e: Exception) {
        e.printStackTrace()
    }
}

/** Adds the rows of the data frame to a table, made or completed with the columns that it lacks. */
fun <R,C,V> DataFrame<R, C, V>.appendPostgreSQL(database : Database, tableName: String) {
    val table = getTable(database, tableName, this)
    insertIntoDynamicTable(database, table, this)
}

/** Makes a table with the columns of the data frame, without its rows, or adds to it the columns that it lacks. */
fun <R, C, V> createTableInDatabase(database: Database, tableName: String, dataFrame: DataFrame<R, C, V>): Table {
    val dynamicTable = createDynamicTable(tableName, dataFrame)

    createOrExtend(database, dynamicTable)

    return dynamicTable
}

/**
 * Creates [table], or gives the existing one the columns and indices it lacks, and the length and nullability of the
 * columns it has (not their type); its other columns and indices stay. All of it or nothing, in one transaction.
 *
 * As the deprecated `SchemaUtils.createMissingTablesAndColumns` of Exposed, which commits each step. The
 * `MigrationUtils.statementsRequiredForDatabaseMigration` it names instead drops the columns [table] does not have, and
 * their data.
 */
private fun createOrExtend(database: Database, table: Table) {
    transaction(database) {
        currentDialectMetadata.resetCaches()
        val executed = mutableSetOf<String>()
        for (step in listOf(
            { SchemaUtils.createStatements(table) },
            { SchemaUtils.addMissingColumnsStatements(table) },
            { SchemaUtils.checkMappingConsistence(table) },
        )) {
            // Each step reads what the one before made; an index may be found missing twice
            for (statement in step().filter { it !in executed }) {
                exec(statement)
                executed += statement
            }
        }
        currentDialectMetadata.resetCaches()
    }
}

/** The Exposed table with the columns of the data frame, not made in the database. */
fun <R, C, V> createDynamicTable(tableName: String, dataFrame: DataFrame<R, C, V>): Table {
    return object : Table(tableName) {
        init {
            for (column in dataFrame.columns()) {
                val columnType = dataFrame.getColumnClass(column)
                val columnName = dataFrame.getColumnName(column)!!
                when (columnType) {
                    String::class -> {
                        varchar(columnName, length = 255).nullable().index()
                    }
                    Int::class -> integer(columnName).nullable()
                    Boolean::class -> bool(columnName).nullable()
                    Float::class -> float(columnName).nullable()
                    Double::class -> double(columnName).nullable()
                    Quantity::class -> double(columnName).nullable()
                    DateTimeTz::class -> datetime(columnName).nullable().index()
                    Instant::class -> timestamp(columnName).nullable().index()
                    java.time.LocalDateTime::class -> timestamp(columnName).nullable().index()
                    ByteArray::class -> binary(columnName).nullable()
                    Geometry::class -> {
                        val srid = getTrailingFourDigitsOrDefault(columnName)
                        val column = geometry(columnName, srid = srid).nullable()
                        this.index(null, false, column, indexType = "GIST")
                    }
                    Point::class -> {
                        val srid = getTrailingFourDigitsOrDefault(columnName)
                        val column = geometry(columnName, srid = srid).nullable()
                        this.index(null, false, column, indexType = "GIST")
                    }
                    LineString::class -> {
                        val srid = getTrailingFourDigitsOrDefault(columnName)
                        val column = geometry(columnName, srid = srid).nullable()
                        this.index(null, false, column, indexType = "GIST")
                    }
                    Polygon::class -> {
                        val srid = getTrailingFourDigitsOrDefault(columnName)
                        val column = geometry(columnName, srid = srid).nullable()
                        this.index(null, false, column, indexType = "GIST")
                    }
                    else -> throw IllegalArgumentException("Unsupported column type: $columnType for column $columnName of table $tableName")
                }
            }
        }
    }
}

/**
 * The four digits that the text ends with, such as the EPSG code of a coordinate system, or [default] if it does not
 * end so.
 */
fun getTrailingFourDigitsOrDefault(str: String, default: Int = 4326): Int {
    return Regex("""(\d{4})$""").find(str)?.value?.toIntOrNull() ?: default
}

/** Inserts the rows of the data frame into the table, in a transaction. */
fun <R, C, V>  insertIntoDynamicTable(database: Database, dynamicTable: Table, dataFrame: DataFrame<R, C, V>) {
    transaction(database) {
        insertRows(dynamicTable, dataFrame)
    }
}

/**
 * Replaces the rows of the table whose time is between [from] and [to], both included, by those of the data frame, in
 * one transaction: the former are deleted, also when the data frame has no row, then all of the latter are inserted.
 *
 * @param column the name of the column of the times, dates with a time or instants
 */
fun <R, C, V>  replaceIntoDynamicTable(database: Database, dynamicTable: Table, dataFrame: DataFrame<R, C, V>, column: String, from: DateTimeTz, to: DateTimeTz) {
    val time = requireNotNull(dynamicTable.columns.find { it.name == column }) { "No column $column in the table ${dynamicTable.tableName}" }
    transaction(database) {
        dynamicTable.deleteWhere {
            // The types of the columns made by createDynamicTable, the first one of the dates in UTC, as they are inserted
            when (time.columnType) {
                is KotlinLocalDateTimeColumnType ->
                    (time as Column<LocalDateTime>).between(from.datetime.toLocalDateTime(TimeZone.UTC), to.datetime.toLocalDateTime(TimeZone.UTC))
                is KotlinInstantColumnType -> (time as Column<Instant>).between(from.datetime, to.datetime)
                else -> throw IllegalArgumentException("The column $column of the table ${dynamicTable.tableName} has no times")
            }
        }
        insertRows(dynamicTable, dataFrame)
    }
}

/** Inserts the rows of the data frame into the table, in the current transaction. */
private fun <R, C, V> insertRows(dynamicTable: Table, dataFrame: DataFrame<R, C, V>) {
    for(row in dataFrame.rows()) {
        dynamicTable.insert {
            for (column in dataFrame.columns()) {
                var value = dataFrame.getValueAt(row, column)
                if(value != null) {
                    val columnName = dataFrame.getColumnName(column)!!
                    val dynamicColumn = dynamicTable.columns.find { it.name == columnName }!! as Column<V>
                    if(value is Quantity<*>) {
                        value = value.amount as V
                    } else if(value is DateTimeTz) {
                        value = value.datetime.toLocalDateTime(TimeZone.UTC) as V
                    } else if(value is java.time.LocalDateTime) {
                        value = value.toInstant(ZoneOffset.UTC).toKotlinInstant() as V
//                    } else if(value is Geometry) {
//                        value = value.toText() as V
                    }
                    it[dynamicColumn] = value
                }
            }
        }
    }
}

/**
 * The date and time of the instant in the [timeZone]; throws a [DateTimeArithmeticException] when they are out of
 * range.
 */
fun Instant.toLocalDateTime(timeZone: TimeZone): LocalDateTime = try {
    java.time.LocalDateTime.ofInstant(this.toJavaInstant(), timeZone.toJavaZoneId()).toKotlinLocalDateTime()
} catch (e: DateTimeException) {
    throw DateTimeArithmeticException(e)
}

private val map = HashMap<String, Table>()

private fun <R, C, V> recreateTable(database: Database, tableName: String, dataFrame: DataFrame<R, C, V>):
        Table {
    return map.getOrPut(tableName, {
        val dynamicTable = createDynamicTable(tableName, dataFrame)

        transaction(database) {
            SchemaUtils.drop(dynamicTable)
        }

        transaction(database) {
            SchemaUtils.create(dynamicTable)
//            SchemaUtils.createMissingTablesAndColumns(dynamicTable)
        }

        transaction(database) {
            dynamicTable.deleteAll()
        }

        dynamicTable
    })
}

private fun <R, C, V> getTable(database: Database, tableName: String, dataFrame: DataFrame<R, C, V>):
        Table {
    return map.getOrPut(tableName, {
        val dynamicTable = createDynamicTable(tableName, dataFrame)

        createOrExtend(database, dynamicTable)

        dynamicTable
    })
}