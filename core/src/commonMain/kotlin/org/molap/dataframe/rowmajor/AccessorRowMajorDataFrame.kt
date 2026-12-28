/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe.rowmajor

import kotlin.reflect.KClass

/**
 * A data frame whose rows are objects, and whose column keys read the values from them; the values cannot be set.
 *
 * @author Luc Girardin
 */
open class AccessorRowMajorDataFrame<R, C : RowMajorDataFrame.Column<R, V>, V>(columns: Array<C>) :
    AbstractRowMajorDataFrame<R, C, V>(*columns) {
    override fun getColumnClass(c: C): KClass<*> {
        return c.type
    }

    override fun getValueAt(r: R, c: C): V {
        return c.getValue(r)
    }

    override fun setValueAt(row: R, column: C, value: V) {
        // ToDo
        //        column.setValue(row, value);
    }

}

/**
 * A column read from the objects of the rows by a function.
 *
 * @author Luc Girardin
 */
open class AccessorRowMajorColumn<R, V>(val name: String, override val type: KClass<*>, private val accessor: (R) -> V): RowMajorDataFrame.Column<R, V> {
    override fun getValue(row: R): V {
        return accessor(row)
    }

    override fun toString(): String {
        return name
    }
}


