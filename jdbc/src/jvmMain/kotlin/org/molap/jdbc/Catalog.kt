/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import java.sql.DatabaseMetaData
import java.sql.ResultSet

/**
 * What a database contains, from the metadata of its driver: its catalogs, schemas, tables and views, their columns,
 * primary and foreign keys and documentation; and how its tables are named in SQL.
 *
 * @author Luc Girardin
 */
class Catalog(private val database: DatabaseConnection) {
    private val connection = database.connection
    private val meta: DatabaseMetaData = connection.metaData
    /** The SQL of the database. */
    val dialect: SqlDialect get() = database.dialect
    private val quoteString = runCatching { meta.identifierQuoteString }.getOrNull()?.trim().orEmpty()

    /** A table or view. [schema] is null where the database has none (SQLite), and so may be [catalog]. */
    data class Table(val catalog: String?, val schema: String?, val name: String, val type: String = "TABLE", val remarks: String? = null) {
        /** Whether it is a view, a materialized one included. */
        val isView: Boolean get() = "VIEW" in type.uppercase()
    }

    /**
     * A column of a table, as the driver describes it: [dataType] is a type of [java.sql.Types], [typeName] its name in
     * the database, and [generated] whether the database computes its values.
     */
    class Column(
        val name: String,
        val dataType: Int,
        val typeName: String,
        val size: Int,
        val digits: Int,
        val nullable: Boolean,
        val remarks: String?,
        val position: Int,
        val generated: Boolean,
    )

    /** The columns [columns] of [table] referencing [referencedColumns] of the table [referenced]. */
    class ForeignKey(
        val name: String?,
        val table: Table,
        val columns: List<String>,
        val referenced: Table,
        val referencedColumns: List<String>,
    )

    /** The catalog of the connection: its current database. */
    val current: String? get() = runCatching { connection.catalog }.getOrNull()

    /** The catalogs (the databases of a server, for most). */
    fun catalogs(): List<String> = runCatching {
        meta.catalogs.use { rs -> buildList { while (rs.next()) rs.getString("TABLE_CAT")?.let { add(it) } } }
    }.getOrDefault(emptyList())

    /** The schemas of [catalog], without those of the database itself. */
    fun schemas(catalog: String? = current): List<String> = runCatching {
        meta.getSchemas(catalog, null).use { rs ->
            buildList {
                while (rs.next()) {
                    val schema = rs.getString("TABLE_SCHEM") ?: continue
                    val owner = runCatching { rs.getString("TABLE_CATALOG") }.getOrNull()
                    if ((catalog == null || owner == null || owner == catalog) && !dialect.isSystem(schema, "")) add(schema)
                }
            }
        }
    }.getOrDefault(emptyList())

    /**
     * The tables of [catalog] in the schemas matching [schemaPattern] (all when null), with the views when [views],
     * without those of the database itself.
     */
    fun tables(catalog: String? = current, schemaPattern: String? = null, views: Boolean = false): List<Table> {
        val found = ArrayList<Table>()
        meta.getTables(catalog, schemaPattern, "%", null).use { rs ->
            while (rs.next()) {
                val type = rs.getString("TABLE_TYPE")?.uppercase() ?: continue
                val schema = rs.getString("TABLE_SCHEM")
                val name = rs.getString("TABLE_NAME") ?: continue
                if ((type in TABLE_TYPES || views && type in VIEW_TYPES) && !dialect.isSystem(schema, name)) {
                    found += Table(rs.getString("TABLE_CAT"), schema, name, type, rs.getString("REMARKS"))
                }
            }
        }
        return found
    }

    /**
     * The columns of [tables] in their order: those of all the tables of [catalog] in one call where the driver can,
     * else table by table.
     */
    fun columns(tables: List<Table>, catalog: String? = current): Map<Table, List<Column>> {
        val bySchemaAndName = HashMap<Pair<String, String>, MutableList<Column>>()
        val _ = runCatching { meta.getColumns(catalog, null, "%", "%").use { rs -> while (rs.next()) addColumn(rs, bySchemaAndName) } }
        for (table in tables) {
            if (key(table) !in bySchemaAndName) {
                val _ = runCatching {
                    meta.getColumns(table.catalog, escape(table.schema), escape(table.name), "%").use { rs ->
                        while (rs.next()) addColumn(rs, bySchemaAndName)
                    }
                }
            }
        }
        return tables.associateWith { table -> bySchemaAndName[key(table)].orEmpty().sortedBy { it.position } }
    }

    /** The columns of [table]. */
    fun columns(table: Table): List<Column> {
        val bySchemaAndName = HashMap<Pair<String, String>, MutableList<Column>>()
        meta.getColumns(table.catalog, escape(table.schema), escape(table.name), "%").use { rs -> while (rs.next()) addColumn(rs, bySchemaAndName) }
        return bySchemaAndName[key(table)].orEmpty().sortedBy { it.position }
    }

    private fun key(table: Table): Pair<String, String> = (table.schema ?: "") to table.name

    private fun addColumn(rs: ResultSet, columns: HashMap<Pair<String, String>, MutableList<Column>>) {
        val key = (rs.getString("TABLE_SCHEM") ?: "") to (rs.getString("TABLE_NAME") ?: return)
        columns.getOrPut(key) { ArrayList() } += Column(
            name = rs.getString("COLUMN_NAME"),
            dataType = rs.getInt("DATA_TYPE"),
            typeName = rs.getString("TYPE_NAME") ?: "",
            size = rs.getInt("COLUMN_SIZE"),
            digits = rs.getInt("DECIMAL_DIGITS"),
            nullable = rs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls,
            remarks = rs.getString("REMARKS"),
            position = rs.getInt("ORDINAL_POSITION"),
            generated = runCatching { rs.getString("IS_GENERATEDCOLUMN") }.getOrNull().equals("YES", ignoreCase = true),
        )
    }

    /** The columns of the primary key of [table], in their order; empty without one. */
    fun primaryKey(table: Table): List<String> {
        val columns = ArrayList<Pair<Int, String>>()
        val _ = runCatching {
            meta.getPrimaryKeys(table.catalog, table.schema, table.name).use { rs ->
                while (rs.next()) columns += rs.getInt("KEY_SEQ") to rs.getString("COLUMN_NAME")
            }
        }
        return columns.sortedBy { it.first }.map { it.second }
    }

    /** The foreign keys of [table]; those not named (SQLite) told apart from their first column on. */
    fun foreignKeys(table: Table): List<ForeignKey> {
        class Row(val name: String?, val referenced: Table, val column: String, val referencedColumn: String, val sequence: Int)

        val rows = ArrayList<Row>()
        val _ = runCatching {
            meta.getImportedKeys(table.catalog, table.schema, table.name).use { rs ->
                while (rs.next()) {
                    rows += Row(
                        name = rs.getString("FK_NAME")?.takeIf { it.isNotBlank() },
                        referenced = Table(rs.getString("PKTABLE_CAT"), rs.getString("PKTABLE_SCHEM"), rs.getString("PKTABLE_NAME")),
                        column = rs.getString("FKCOLUMN_NAME"),
                        referencedColumn = rs.getString("PKCOLUMN_NAME"),
                        sequence = rs.getInt("KEY_SEQ"),
                    )
                }
            }
        }
        val keys = LinkedHashMap<String, MutableList<Row>>()
        var unnamed = 0
        for (row in rows) {
            if (row.name == null && row.sequence <= 1) unnamed++
            keys.getOrPut("${row.name ?: "#$unnamed"}|${row.referenced.schema}|${row.referenced.name}") { ArrayList() } += row
        }
        return keys.values.map { key ->
            val sorted = key.sortedBy { it.sequence }
            ForeignKey(key.first().name, table, sorted.map { it.column }, key.first().referenced, sorted.map { it.referencedColumn })
        }
    }

    /** The documentation the vendor finds apart from the remarks, by schema, table and column (null for a table). */
    fun descriptions(): Map<Triple<String, String, String?>, String> =
        database.vendor?.let { runCatching { it.descriptions(connection) }.getOrNull() }.orEmpty()

    /** [name] as an identifier of SQL, quoted so that its case and characters are kept. */
    fun quote(name: String): String = if (quoteString.isEmpty()) name else quoteString + name.replace(quoteString, quoteString + quoteString) + quoteString

    /** [table] as named in SQL: qualified by its schema (by its catalog where the catalogs are the schemas, MySQL). */
    fun sql(table: Table): String {
        val qualifier = table.schema ?: table.catalog?.takeIf { dialect.catalogsAreSchemas }
        return listOfNotNull(qualifier, table.name).joinToString(".") { quote(it) }
    }

    /** [name] as a pattern of the metadata matching itself only. */
    private fun escape(name: String?): String? {
        val escape = runCatching { meta.searchStringEscape }.getOrNull()
        if (name == null || escape.isNullOrEmpty()) return name
        return name.replace(escape, escape + escape).replace("_", escape + "_").replace("%", escape + "%")
    }

    companion object {
        /** The types of the tables of the users ("BASE TABLE" for H2, "PARTITIONED TABLE" for PostgreSQL). */
        val TABLE_TYPES: Set<String> = setOf("TABLE", "BASE TABLE", "PARTITIONED TABLE")
        /** The types of the views, as the drivers name them. */
        val VIEW_TYPES: Set<String> = setOf("VIEW", "MATERIALIZED VIEW")
    }
}
