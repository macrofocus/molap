/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import kotlin.reflect.KClass

/*
 * Schemas: the columns a data frame is expected to have, their classes and whether they may hold nulls, after Kotlin
 * DataFrame's @DataSchema, schema(), cast<T>() and convertTo<T>(). A schema can be written by hand or generated from
 * an interface annotated with [ColumnSchema] by the processor of molap-ksp (an object <Interface>Schema holding a
 * typed ColumnKey per property, and the functions to read a row as the interface).
 */

/**
 * Marks an interface whose properties describe the columns of data frames, for the processor of molap-ksp:
 * ```
 * @ColumnSchema interface Sale { val price: Double; val city: String? }
 * df.cast(SaleSchema).filter { it[SaleSchema.price] > 3.0 }
 * df.toSaleList()
 * ```
 *
 * @author Luc Girardin
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class ColumnSchema

/**
 * The name of the column of a property of a [ColumnSchema], where not the name of the property.
 *
 * @author Luc Girardin
 */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class ColumnName(val name: String)

/**
 * A column of a schema: its [name], the [type] of its values and whether it may hold nulls.
 *
 * @author Luc Girardin
 */
data class SchemaColumn(val name: String, val type: KClass<*>, val nullable: Boolean) {
    override fun toString(): String = "$name: ${type.simpleName}${if (nullable) "?" else ""}"
}

/**
 * The columns a data frame is expected to have.
 *
 * @author Luc Girardin
 */
interface DataSchema {
    /** The columns of the class, in order. */
    val columns: List<SchemaColumn>
}

/** A schema of the [columns]. */
fun dataSchemaOf(vararg columns: SchemaColumn): DataSchema = SimpleSchema(columns.asList())

private data class SimpleSchema(override val columns: List<SchemaColumn>) : DataSchema {
    override fun toString(): String = columns.joinToString(", ", "{", "}")
}

/** Whether a value of the [column] is null (from its column held in memory where it can, else read). */
fun <C> DataFrame<*, C, *>.isNullable(column: C): Boolean {
    val slice = columnSlice(column)
    if (slice != null && slice.addresses == null) return slice.column.hasNulls
    return readValues(column).any { it == null }
}

/** The schema of the data frame as it is: its columns, their classes and whether they hold nulls. */
fun DataFrame<*, String, *>.schema(): DataSchema =
    SimpleSchema(columns().map { SchemaColumn(it, getColumnClass(it), isNullable(it)) })

/**
 * The data frame, checked to be of the [schema]: every column of it present, of its class or holding only values of
 * it (any for Any, any number for Number), without nulls where it may not have them; fails with all that does not fit
 * ([IllegalArgumentException]). The other columns are kept.
 */
fun <R, V> DataFrame<R, String, V>.cast(schema: DataSchema): DataFrame<R, String, V> {
    val problems = ArrayList<String>()
    for (column in schema.columns) {
        if (!columnIndex.contains(column.name)) {
            problems.add("no column ${column.name}")
            continue
        }
        val type = getColumnClass(column.name)
        // of the class, or holding only values of it (a column of a subclass, of a class more general)
        val fits = column.type == Any::class || type == column.type || (column.type == Number::class && type in ColumnSlice.NUMERIC) ||
            readValues(column.name).all { it == null || column.type.isInstance(it) }
        if (!fits) problems.add("${column.name} is ${type.simpleName}, not ${column.type.simpleName}")
        if (!column.nullable && isNullable(column.name)) problems.add("${column.name} has nulls")
    }
    require(problems.isEmpty()) { "Not of the schema $schema: ${problems.joinToString("; ")}" }
    return this
}

/**
 * The columns of the [schema], in its order, converted to its classes (as [convert]): a column missing and nullable
 * added, all null; a column missing and not nullable fails, as does a null where the schema has none (when read).
 */
fun <R> DataFrame<R, String, *>.convertTo(schema: DataSchema): DataFrame<R, String, Any?> {
    for (column in schema.columns) {
        require(columnIndex.contains(column.name) || column.nullable) { "No column ${column.name} (not nullable in the schema)" }
    }
    @Suppress("UNCHECKED_CAST")
    var result = this as DataFrame<R, String, Any?>
    for (column in schema.columns) {
        result = if (!result.columnIndex.contains(column.name)) {
            result.add(column.name, column.type) { null }
        } else if (column.type != Any::class && result.getColumnClass(column.name) != column.type) {
            result.convert(column.name).to(column.type)
        } else result
        if (!column.nullable) {
            result = result.update(column.name).where { _, v -> v == null }.with { row, _ ->
                throw IllegalArgumentException("Null in the column ${column.name} (row ${row.key}), not nullable in the schema")
            }
        }
    }
    return result.select(schema.columns.map { it.name })
}
