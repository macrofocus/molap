/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.csv.readCsv
import org.molap.dataframe.DataFrame
import org.molap.dataframe.readValues

/** The data of the examples: a small table of sales, in the resources of the tests. */
object Data {
    /** The text of `sales.csv`: date, region, city, product, units, price (12 rows). */
    val salesCsv: String by lazy { resource("sales.csv") }

    /** The sales, read as the guide reads them in "Creating frames". */
    fun sales(): DataFrame<Int, String, Any?> = DataFrame.readCsv(salesCsv)

    fun resource(name: String): String =
        Data::class.java.classLoader.getResource(name)?.readText() ?: error("No resource $name")
}

/** The values of a column, in the order of the rows. */
fun <C> DataFrame<*, C, *>.valuesOf(column: C): List<Any?> = readValues(column).toList()
