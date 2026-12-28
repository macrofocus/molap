/*
 * Copyright (c) 2021 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.geojson

import org.molap.json.tree.JsonObject
import org.macrofocus.kts.geom.Geometry
import org.molap.dataframe.AbstractDataFrame
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * The features of a GeoJSON text as a data frame: a row per feature, a column per property found in any of them and, if
 * they have geometries, a last column with these.
 *
 * @author Luc Girardin
 */
expect class GeoJSONDataFrame(json: String): AbstractDataFrame<Int, String, Any?> {
    /** The geometry of the row at the [rowIndex] as it is in the file, null if it has none. */
    fun getJsonGeometry(rowIndex: Int) : JsonObject?

    /** The geometry of the row at the [rowIndex], null if it has none or if it cannot be read. */
    fun getGeometry(rowIndex: Int) : Geometry?

    override fun getRowClass(row: Int): KClass<*>?
    override fun getColumnClass(column: String): KClass<*>
    override fun getValueAt(row: Int, column: String): Any?
    override val rowIndex: UniqueIndex<Int>
    override val columnIndex: UniqueIndex<String>
}