/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import org.molap.dataframe.ColumnSlice
import org.molap.dataframe.DataColumn
import org.molap.dataframe.DataColumnBuilder
import org.molap.dataframe.ObjectColumn
import org.molap.dataframe.SlicedDataFrame
import org.molap.dataframe.AbstractDataFrame
import org.molap.dataframe.ColumnarDataFrame
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Statement
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.KClass

/**
 * What is read from a database: a table, or the result of a query.
 *
 * @author Luc Girardin
 */
sealed interface DatabaseSource {
    /** A table or view, read whole. */
    data class Table(val table: Catalog.Table) : DatabaseSource

    /** The result of the query [sql]. */
    data class Query(val sql: String) : DatabaseSource
}

/**
 * A table or query read: its rows as a data frame, and whether rows were left out at the limit of the read.
 *
 * @author Luc Girardin
 */
class DatabaseRead(val frame: JdbcDataFrame, val truncated: Boolean)

/**
 * Reads [source] into a data frame: the rows streamed (fetched [fetchSize] at a time, in a transaction where the
 * database fetches so only then), at most [limit] of them (one more is asked for, to know whether rows were left
 * out), the number read given to [progress] every [fetchSize] rows. [isCancelled] is asked at each row: when it says so
 * the query is cancelled and a [CancellationException] thrown.
 */
fun DatabaseConnection.read(
    source: DatabaseSource,
    limit: Int? = null,
    fetchSize: Int = 1000,
    progress: ((rows: Int) -> Unit)? = null,
    isCancelled: () -> Boolean = { false },
): DatabaseRead {
    val sql = when (source) {
        is DatabaseSource.Table -> "SELECT * FROM ${Catalog(this).sql(source.table)}"
        is DatabaseSource.Query -> source.sql.trim().removeSuffix(";")
    }
    return streaming(this) {
        connection.createStatement().use { statement ->
            statement.fetchSize = fetchSize
            if (limit != null && limit < Int.MAX_VALUE) statement.maxRows = limit + 1
            statement.executeQuery(sql).use { rs -> readResult(this, statement, rs, limit, fetchSize, progress, isCancelled) }
        }
    }
}

/** Reads the result [rs] of [statement] as [read] does. */
fun DatabaseConnection.read(
    statement: Statement,
    rs: ResultSet,
    limit: Int? = null,
    progress: ((rows: Int) -> Unit)? = null,
    isCancelled: () -> Boolean = { false },
): DatabaseRead = readResult(this, statement, rs, limit, maxOf(statement.fetchSize, 1000), progress, isCancelled)

private fun readResult(
    database: DatabaseConnection,
    statement: Statement,
    rs: ResultSet,
    limit: Int?,
    every: Int,
    progress: ((Int) -> Unit)?,
    isCancelled: () -> Boolean,
): DatabaseRead {
    val metaData = rs.metaData
    val count = metaData.columnCount
    val vendor = database.vendor
    val readers = (1..count).map { vendor?.reader(metaData, it) ?: ColumnReaders.of(metaData, it) }
    val names = uniqueNames((1..count).map { c -> runCatching { metaData.getColumnLabel(c) }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Column $c" })
    val columns = List(count) { ColumnBuilder() }
    var rows = 0
    var truncated = false
    fun stop() {
        if (database.dialect.cancelsToStop) {
            val _ = runCatching { statement.cancel() }
        }
    }
    while (rs.next()) {
        if (isCancelled()) {
            stop()
            throw CancellationException("Reading cancelled")
        }
        if (limit != null && rows >= limit) {
            truncated = true
            stop()
            break
        }
        for (c in 0 until count) columns[c].add(readers[c].read(rs, c + 1))
        rows++
        if (progress != null && rows % every == 0) progress(rows)
    }
    progress?.invoke(rows)
    val classes = readers.mapIndexed { c, reader -> if (reader.type == Any::class) columns[c].narrow() else reader.type }
    return DatabaseRead(JdbcDataFrame(names, classes, columns.map { it.values() }, rows), truncated)
}

/** Runs [block], the rows of its queries fetched as they are read (PostgreSQL does so in a transaction only). */
private inline fun <T> streaming(database: DatabaseConnection, block: () -> T): T {
    val connection: Connection = database.connection
    if (!database.dialect.streamsInTransaction || !connection.autoCommit) return block()
    connection.autoCommit = false
    try {
        return block()
    } finally {
        val _ = runCatching { connection.rollback() }
        val _ = runCatching { connection.autoCommit = true }
    }
}

/** [names] made unique: the second "id" becomes "id (2)". */
private fun uniqueNames(names: List<String>): List<String> {
    val used = HashSet<String>()
    return names.map { name ->
        var unique = name
        var n = 2
        while (!used.add(unique)) unique = "$name (${n++})"
        unique
    }
}

/** The values of a column as they are read, the texts repeated kept once. */
private class ColumnBuilder {
    private var values = arrayOfNulls<Any?>(256)
    private var size = 0
    private var texts: HashMap<String, String>? = HashMap()

    fun add(value: Any?) {
        if (size == values.size) values = values.copyOf(size * 2)
        values[size++] = if (value is String) intern(value) else value
    }

    private fun intern(text: String): String {
        val map = texts ?: return text
        map[text]?.let { return it }
        if (map.size >= MAX_INTERNED) {
            texts = null
            return text
        }
        map[text] = text
        return text
    }

    fun values(): Array<Any?> {
        texts = null
        return if (size == values.size) values else values.copyOf(size)
    }

    /** The class of the values of a column of no declared type, the numbers widened to one class. */
    fun narrow(): KClass<*> {
        val classes = HashSet<KClass<*>>()
        for (i in 0 until size) values[i]?.let { classes += it::class }
        val type = when {
            classes.isEmpty() -> return String::class
            classes.size == 1 -> return classes.first()
            classes.all { it == Int::class || it == Long::class } -> Long::class
            classes.all { it == Int::class || it == Long::class || it == Double::class } -> Double::class
            else -> return Any::class
        }
        for (i in 0 until size) {
            val value = values[i] as? Number ?: continue
            values[i] = if (type == Long::class) value.toLong() else value.toDouble()
        }
        return type
    }

    companion object {
        private const val MAX_INTERNED = 10_000
    }
}

/**
 * The rows of a table or query read from a database, column by column: held as the columns of a column store (numbers
 * unboxed, texts in dictionaries) where all the values of a column are of its class, else as they were read.
 *
 * @author Luc Girardin
 */
class JdbcDataFrame internal constructor(
    names: List<String>,
    private val classes: List<KClass<*>>,
    columns: List<Array<Any?>>,
    rows: Int,
) : AbstractDataFrame<Int, String, Any?>(), ColumnarDataFrame<String>, SlicedDataFrame<String> {
    override val isStill: Boolean get() = true
    override val rowIndex: UniqueIndex<Int> = IntegerRangeUniqueIndex(0, rows - 1)
    override val columnIndex: UniqueIndex<String> = DefaultUniqueIndex(*names.toTypedArray())

    private val data: List<DataColumn<*>> = columns.mapIndexed { i, values -> columnOf(classes[i], values, rows) }

    override fun getRowClass(row: Int): KClass<*> = Any::class

    override fun getColumnClass(column: String): KClass<*> = classes[columnIndex.getAddress(column)]

    override fun getValueAt(row: Int, column: String): Any? = data[columnIndex.getAddress(column)][row]

    override fun readColumn(column: String, from: Int, to: Int, into: Array<Any?>): Boolean {
        val c = columnIndex.getAddress(column)
        if (c < 0) return false
        data[c].copyInto(from, to, into)
        return true
    }

    override fun columnSlice(column: String): ColumnSlice? {
        val c = columnIndex.getAddress(column)
        return if (c < 0) null else ColumnSlice(data[c], null)
    }

    private companion object {
        /** The values as a column: unboxed or in a dictionary when they are all of the [type], else as they are. */
        fun columnOf(type: KClass<*>, values: Array<Any?>, rows: Int): DataColumn<*> {
            val exact = when (type) {
                Double::class -> values.all { it == null || it is Double }
                Int::class -> values.all { it == null || it is Int }
                Long::class -> values.all { it == null || it is Long }
                Boolean::class -> values.all { it == null || it is Boolean }
                String::class -> values.all { it == null || it is String }
                else -> false
            }
            if (!exact) return ObjectColumn<Any?>(if (values.size == rows) values else values.copyOf(rows), type)
            val builder = DataColumnBuilder(type, rows)
            for (r in 0 until rows) builder.add(values[r])
            return builder.build()
        }
    }
}
