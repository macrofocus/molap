/*
 * Copyright (c) 2014 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.aggregates.cube


/**
 * The columns that the rows are grouped by, from the outermost level to the innermost.
 *
 * @author Luc Girardin
 */
class Dimensions(vararg path: Any?) {
    /** The columns, from the outermost level to the innermost. */
    val path: Array<out Any?> = path
    /** The level of each column, from 0. */
    val columnIndex: MutableMap<Any?, Int?>? = HashMap()
//    private val orderedColumns: MutableList<OrderedColumn?>? = ArrayList()

//    fun createOrderedGroup(group: Group?): Group? {
//        val path = arrayOfNulls<Any?>(orderedColumns!!.size)
//        for (i in orderedColumns.indices) {
//            val orderedColumn = orderedColumns[i]
//            path[i] = group.getPath(orderedColumn!!.index)
//        }
//        return GroupFactory.create(path)
//    }
//
    /** These dimensions with more [columns] as levels below. */
    fun drillDown(vararg columns: Any?): Dimensions? {
        val path = arrayOfNulls<Any?>(path.size + columns.size)
        this.path.copyInto(path, 0, 0, this.path.size)
        columns.copyInto(path, this.path.size, 0, columns.size)
        return create(*path)
    }
//
    /** These dimensions without the innermost level, null if there is no level. */
    fun drillUp(): Dimensions? {
//        assert(path!!.size > 0) { this }
        return if (path.size > 0) {
            val path = arrayOfNulls<Any?>(path.size - 1)
            this.path.copyInto(path, 0, 0, path.size)
            create(*path)
        } else {
            null
        }
    }

    /** The column of the innermost level. */
    val last: Any?
        get() = path[path.size - 1]

    override fun equals(o: Any?): Boolean {
        if (this === o) return true
        if (o !is Dimensions) return false
        val path1 =
            o as Dimensions?
        // Probably incorrect - comparing Object[] arrays with Arrays.equals
        return path.contentEquals(path1!!.path)
    }

    override fun hashCode(): Int {
        return path.contentHashCode()
    }

//    override fun toString(): String {
//        return "Dimensions{" +
//                "path=" + java.util.Arrays.toString(path) +
//                '}'
//    }
//
    /** The level of the [column], from 0; null if the rows are not grouped by it. */
    fun getIndex(column: Any?): Int? {
        return columnIndex!![column]
    }
//
//    private class OrderedColumn(val column: Any?, val index: Int) :
//        Comparable<OrderedColumn?> {
//
//        override fun equals(o: Any?): Boolean {
//            if (this === o) return true
//            if (o == null || javaClass != o.javaClass) return false
//            val that =
//                o as OrderedColumn?
//            return column == that!!.column
//        }
//
//        override fun hashCode(): Int {
//            return column.hashCode()
//        }
//
//        override fun compareTo(o: OrderedColumn?): Int {
//            val x = getId(column)
//            val y = getId(o!!.column)
//            return if (x < y) -1 else if (x == y) 0 else 1
//        }
//
//        companion object {
//            private val ids: MutableMap<Any?, Long?>? = WeakHashMap<Any?, Long?>()
//            private val nextId: AtomicLong? = AtomicLong(0)
//            private fun getId(column: Any?): Long {
//                if (!ids!!.containsKey(column)) {
//                    ids[column] = nextId.getAndIncrement()
//                }
//                return ids[column]!!
//            }
//        }
//
//    }
//
    companion object {
        private operator fun get(vararg path: Any?): Dimensions {
            return Dimensions(*path)
        }

        /** The dimensions of these columns, from the outermost level to the innermost. */
        fun create(vararg path: Any?): Dimensions {
            return get(*path)
        }
    }
//
    init {
//        this.path = path
//        columnIndex = HashMap()
        for (i in 0 until path.size) {
            val column = path[i]
            columnIndex!![column] = i
        }
//        orderedColumns = java.util.ArrayList<OrderedColumn?>()
//        for (i in 0 until path.size) {
//            val column = path[i]
//            orderedColumns.add(OrderedColumn(column, i))
//        }
//        java.util.Collections.sort(orderedColumns)
    }
}