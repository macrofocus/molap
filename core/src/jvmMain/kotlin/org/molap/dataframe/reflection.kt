/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.index.IntegerRangeUniqueIndex
import kotlin.reflect.KClass
import kotlin.reflect.KProperty1
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor
import kotlin.reflect.jvm.jvmErasure

/*
 * Data frames to and from objects through their properties (the JVM: kotlin-reflect), after Kotlin DataFrame's
 * List<T>.toDataFrame() and toListOf<T>().
 */

/**
 * A column store of the objects, a column per property of the class [T] (in the order of its primary constructor,
 * then the others by name), unboxed where the property is a number, its rows numbered from 0.
 */
inline fun <reified T : Any> List<T>.toColumnStore(): ColumnStoreDataFrame<Int, String> = toColumnStore(T::class)

/** As [toColumnStore], of the objects of the class [type]. */
fun <T : Any> List<T>.toColumnStore(type: KClass<T>): ColumnStoreDataFrame<Int, String> {
    val parameters = type.primaryConstructor?.parameters?.mapNotNull { it.name } ?: emptyList()
    val properties = type.memberProperties
        .sortedWith(compareBy<KProperty1<T, *>> { parameters.indexOf(it.name).let { i -> if (i < 0) Int.MAX_VALUE else i } }.thenBy { it.name })
    return ColumnStoreDataFrame(IntegerRangeUniqueIndex(0, size - 1), properties.map { property ->
        val builder = DataColumnBuilder(property.returnType.jvmErasure, size, lenient = true)
        for (element in this) builder.add(property.get(element))
        property.name to builder.build()
    })
}

/**
 * The rows as objects of the class [T], made by its primary constructor, each parameter given the value of the column
 * of its name (numbers converted to the class of the parameter); a parameter with a default value and no column takes
 * its default. Fails if a parameter has neither.
 */
inline fun <reified T : Any> DataFrame<*, String, *>.toListOf(): List<T> = toListOf(T::class)

/** As [toListOf], with the objects of the class [type]. */
fun <T : Any> DataFrame<*, String, *>.toListOf(type: KClass<T>): List<T> {
    val constructor = requireNotNull(type.primaryConstructor) { "${type.simpleName} has no primary constructor" }
    val parameters = constructor.parameters
    val columns = parameters.map { p ->
        if (columnIndex.contains(p.name!!)) readValues(p.name!!)
        else {
            require(p.isOptional) { "No column ${p.name} for the parameter of ${type.simpleName}" }
            null
        }
    }
    return List(rowCount) { r ->
        val arguments = HashMap<kotlin.reflect.KParameter, Any?>()
        parameters.forEachIndexed { i, p ->
            val values = columns[i] ?: return@forEachIndexed
            arguments[p] = convertValue(values[r], p.type.jvmErasure, p.name)
        }
        constructor.callBy(arguments)
    }
}
