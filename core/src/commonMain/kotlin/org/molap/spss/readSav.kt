/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.spss

import org.molap.dataframe.ColumnStoreDataFrame
import org.molap.dataframe.DataFrame
import org.molap.dataframe.dataColumnOf
import org.molap.index.IntegerRangeUniqueIndex

/**
 * Reads a data file of SPSS (.sav) as the SPSSTableModel of the Java applications: a column per variable, by its
 * name; the numbers of a numeric variable without labels of its values, the label of the value of one with labels
 * (null for a value without a label), the text of a string variable. Null where a number is system-missing; the values
 * declared missing are kept, with their labels ("Don't know"), as the Java applications show them.
 */
fun DataFrame.Companion.readSav(content: ByteArray): DataFrame<Int, String, Any?> {
    val sav = SavFile.read(content)
    val rows = sav.rowCount
    val columns = sav.variables.map { variable ->
        val numbers = variable.numbers
        val strings = variable.strings
        val column = when {
            numbers != null && variable.valueLabels.isEmpty() ->
                dataColumnOf(Double::class, (0 until rows).map { r -> numbers[r].takeUnless { it.isNaN() } })
            numbers != null ->
                dataColumnOf(String::class, (0 until rows).map { r -> numbers[r].takeUnless { it.isNaN() }?.let { variable.valueLabels[it] } })
            else -> dataColumnOf(String::class, (0 until rows).map { r -> strings?.getOrNull(r) })
        }
        variable.name to column
    }
    return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, rows - 1), columns)
}
