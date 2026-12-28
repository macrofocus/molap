/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.convert.AutoConverter
import org.molap.convert.TypeConverter
import org.molap.importer.DataFrameReader
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * A data frame that holds a copy of the values read, any objects, with numbered rows and columns of distinct names; an
 * [AutoConverter] can find the types of its columns.
 *
 * @author Luc Girardin
 */
class SimpleDataFrame : AbstractMutableDataFrame<Int, String, Any?>, ColumnarDataFrame<String> {
    //    private MutableSeries<Integer,Object>[] series;
    override val columnIndex: DefaultUniqueIndex<String>
    override val rowIndex: UniqueIndex<Int>

    private var objects: Array<Array<Any?>>
    private val classes: Array<KClass<*>?>

    constructor(reader: DataFrame<Int,String,Any?>, autoConverter: AutoConverter? = null) {
        val names = arrayOfNulls<String>(reader.columnCount)
        classes = arrayOfNulls<KClass<*>>(reader.columnCount)

        for (i in 0..<reader.columnCount) {
            val columnName: Any? = reader.getColumnName(reader.getColumnKey(i))
            if (columnName != null) {
                names[i] = columnName.toString()
            } else {
                names[i] = null
            }
            classes[i] = reader.getColumnClass(reader.getColumnKey(i))
        }

        objects = Array(reader.rowCount) { arrayOfNulls(reader.columnCount) }
        for (row in 0..<reader.rowCount) {
            for (column in 0..<reader.columnCount) {
                var o: Any? = reader.getValueAt(reader.getRowKey(row), reader.getColumnKey(column))
                if (row > 0) {
                    if (objects[row - 1][column] != null) {
                        if (objects[row - 1][column] == o) {
                            o = objects[row - 1][column]
                        }
                    }
                }
                objects[row][column] = o
            }
        }

        val columns = arrayOfNulls<String>(names.size)
        val unique: MutableSet<String> = HashSet<String>()
        for (i in names.indices) {
            if (names[i] != null) {
                var header: String = names[i]!!
                val c = 0
                while (unique.contains(header)) {
                    header = "$header-$c"
                }
                columns[i] = header
                unique.add(header)
            } else {
                columns[i] = i.toString()
            }
        }
        columnIndex = DefaultUniqueIndex<String>(*columns.requireNoNulls())

        rowIndex = IntegerRangeUniqueIndex(0, objects.size - 1)

        if (autoConverter != null) {
            autoConvert(autoConverter)
        }
    }

    constructor(reader: DataFrameReader, autoConverter: AutoConverter? = null) {
        val names: Array<String?> = arrayOfNulls(reader.columnCount)
        classes = arrayOfNulls<KClass<*>>(reader.columnCount)
        for (i in 0..<reader.columnCount) {
            val columnName: Any? = reader.getColumnName(i)
            if (columnName != null) {
                names[i] = columnName.toString()
            } else {
                names[i] = null
            }
            classes[i] = reader.getClass(i)
        }
        var previousRow: Array<Any?>? = null
        if (reader.rowCount == -1) {
            val rows: MutableList<Array<Any?>> = ArrayList<Array<Any?>>()
            while (reader.hasMoreRow()) {
                reader.nextRow()
                if (reader.hasMoreColumn()) {
                    val row = arrayOfNulls<Any>(reader.columnCount)
                    var dataFound = false
                    for (i in 0..<reader.columnCount) {
                        val feature: Any?
                        if (reader.hasMoreColumn()) {
                            feature = reader.nextColumn()
                            if (feature != null) {
                                row[i] = feature
                                if (previousRow != null) {
                                    if (previousRow[i] != null) {
                                        if (previousRow[i] == row[i]) {
                                            row[i] = previousRow[i]
                                        }
                                    }
                                }
                                dataFound = true
                            }
                        } else {
                            row[i] = null
                        }
                    }
                    if (dataFound) {
                        rows.add(row)
                        previousRow = row
                    }
                }
            }
            objects = Array<Array<Any?>>(rows.size) { row ->
                rows[row]
            }
        } else {
            objects = Array(reader.rowCount) { arrayOfNulls(reader.columnCount) }
            for (row in 0..<reader.rowCount) {
                for (column in 0..<reader.columnCount) {
                    var o: Any? = reader.nextColumn()
                    if (row > 0) {
                        if (objects[row - 1][column] != null) {
                            if (objects[row - 1][column] == o) {
                                o = objects[row - 1][column]
                            }
                        }
                    }
                    objects[row][column] = o
                }
                reader.nextRow()
            }
        }

        val columns = arrayOfNulls<String>(names.size)
        val unique: MutableSet<String> = HashSet<String>()
        for (i in names.indices) {
            if (names[i] != null) {
                var header: String = names[i]!!
                val c = 0
                while (unique.contains(header)) {
                    header = "$header-$c"
                }
                columns[i] = header
                unique.add(header)
            } else {
                columns[i] = i.toString()
            }
        }
        columnIndex = DefaultUniqueIndex<String>(*columns.requireNoNulls())

        rowIndex = IntegerRangeUniqueIndex(0, objects.size - 1)

        if (autoConverter != null && !reader.isHasClassHeader) {
            autoConvert(autoConverter)
        }
    }

    override fun getRowClass(integer: Int): KClass<*> {
        return Any::class
    }

    override fun getColumnClass(s: String): KClass<*> {
        return classes[address(s)]!!
    }

    override fun getValueAt(row: Int, column: String): Any? {
        return objects[row][address(column)]
    }

    /** The address of the column last looked up ([address]): a hint, checked against the key at it. */
    private var lastAddress = 0

    /**
     * The address of [column]: that of the column last looked up, or of the next one (a row read column after
     * column), when its key is this very string, without hashing it (each cell hashed the name of its column, which
     * the browsers compute again each time); looked up in the index otherwise. Safe from any thread: an Int is written
     * whole, and a stale one is checked against the key it gives.
     */
    private fun address(column: String): Int {
        val last = lastAddress
        val count = columnIndex.size
        if (last < count && columnIndex.getKey(last) === column) return last
        val next = last + 1
        if (next < count && columnIndex.getKey(next) === column) {
            lastAddress = next
            return next
        }
        val address = columnIndex.getAddress(column)
        if (address >= 0) lastAddress = address
        return address
    }

    /** The values held row by row, read for a column with its address looked up once. */
    override fun readColumn(column: String, from: Int, to: Int, into: Array<Any?>): Boolean {
        val c = columnIndex.getAddress(column)
        if (c < 0) return false
        val rows = objects
        for (r in from until to) into[r - from] = rows[r][c]
        return true
    }

    override fun setValueAt(row: Int, column: String, value: Any?) {
        val c = address(column)
        if (objects[row][c] !== value) {
            objects[row][c] = value

            notifyDataFrameChanged(DataFrameEvent<Int, String>(null, null, true))
        }
    }

    private fun autoConvert(autoConverter: AutoConverter) {
        var fireEvent = false
        for (column in 0..<columnCount) {
            val c = column
            val input: TypeConverter.Input = object : TypeConverter.Input {
                override fun getType(): KClass<*> {
                    return getColumnClass(getColumnKey(c))
                }

                override fun get(index: Int): Any? {
                    return getValueAt(index, getColumnKey(c))
                }

                override fun size(): Int {
                    return rowCount
                }
            }
            val output: TypeConverter.Output = object : TypeConverter.Output {
                override fun setType(type: KClass<*>?) {
                    classes[c] = type
                }

                override fun set(index: Int, value: Any?) {
                    objects[index][c] = value
                }
            }

            fireEvent = fireEvent or autoConverter.convert(input, output)
        }
        if (fireEvent) {
            notifyDataFrameChanged(DataFrameEvent<Int, String>(null, null, true))
        }
    }
}
