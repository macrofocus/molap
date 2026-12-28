/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.postgresql.exposed

import net.postgis.jdbc.PGgeometry
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ColumnType
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.api.PreparedStatementApi
import org.macrofocus.kts.geom.Geometry
import org.macrofocus.kts.io.WKTReader
import org.macrofocus.kts.io.WKTWriter

/**
 * A PostGIS geometry column of Exposed, of the geometry [type] and the spatial reference [srid], read from well-known
 * text.
 *
 * @author Luc Girardin
 */
class GeometryColumnType(val srid: Int = 4326, val type: String) : ColumnType<Geometry>() {
    private val wktReader = WKTReader() // Parses WKT strings into Geometry objects
    private val wktWriter = WKTWriter() // Converts Geometry objects to WKT strings

    override fun sqlType(): String = "GEOMETRY($type, $srid)"

    override fun valueFromDB(value: Any): Geometry? {
        return when (value) {
            is String -> wktReader.read(value) // Convert WKT string to Geometry
            else -> throw IllegalArgumentException("Unexpected value: $value")
        }
    }

    override fun valueToDB(value: Geometry?): Any? = value

    override fun notNullValueToDB(value: Geometry): Any {
        return valueToDB(value) ?: throw IllegalArgumentException("Value cannot be null")
    }

    override fun setParameter(stmt: PreparedStatementApi, index: Int, value: Any?) {
        if (value == null) {
            stmt.setNull(index, GeometryColumnType(type = "Geometry")) // PostGIS uses custom type `GEOMETRY`
        } else {
            if(value is Geometry) {
                stmt.set(index, PGgeometry(value.toText()), this)
            } else {
                stmt.set(index, value, this)
            }
        }
    }
}

/** Declares a PostGIS column of geometries of the [type], in the spatial reference [srid]. */
fun Table.geometry(name: String, type: String = "Geometry", srid: Int = 4326): Column<Geometry> =
    registerColumn(name, GeometryColumnType(srid, type))