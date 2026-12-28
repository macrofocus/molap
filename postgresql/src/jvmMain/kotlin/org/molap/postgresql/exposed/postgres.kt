/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.postgresql.exposed

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.Table
import kotlin.reflect.full.memberProperties
import kotlin.reflect.jvm.isAccessible

/** Declares a `numeric` column, read as longs. */
public fun Table.numeric(name: String): Column<Long> = registerColumn(name, LongColumnType())

/** The values of the row by the names of their columns, null for those that were not read. */
fun ResultRow.toMap(): Map<String, Any?> {
    val mutableMap = mutableMapOf<String, Any?>()
    val dataList = this::class.memberProperties.find { it.name == "data" }?.apply {
        isAccessible = true
    }?.call(this) as Array<*>
    fieldIndex.entries.forEach { entry ->
        val column = entry.key as Column<*>
        val value = dataList[entry.value]
//        if(value != null) {
//            val cl = value::class
//            println("${dataList[entry.value]} ${cl}")
//        }
//        if(value is BigDecimal)
//            mutableMap[column.name] = value.toDouble()
//        else
//            mutableMap[column.name] = dataList[entry.value] as Any?
        mutableMap[column.name] = null
    }
    return mutableMap
}
