/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

import org.molap.platform.copyOnWriteList
import org.molap.platform.sharedLazy
import org.molap.platform.tellAll
import org.molap.index.DefaultUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass

/**
 * The rows of a data frame with columns of one's choice: those it has, also under another name, those of another data
 * frame with the same rows, and calculated ones.
 *
 * @author Luc Girardin
 */
class WrappedDataFrame<R, C, V>(dataFrame: DataFrame<R, C, V>) : ReMappedDataFrame<R, C, V>(dataFrame, object : ReMappedRecipe<R,C> {
    override fun buildRowIndex(): UniqueIndex<R> {
        return dataFrame.rowIndex
    }

    override fun buildColumnIndex(): UniqueIndex<C> {
        return dataFrame.columnIndex
    }
}), ColumnarDataFrame<C>, SlicedDataFrame<C> {
    /** The data frame wrapped, that given last ([setDataFrame]). */
    var dataFrame: DataFrame<R, C, V> = dataFrame
        private set
    private val keys: MutableList<C> = ArrayList<C>()
    private val columns: MutableMap<C, Column<R, C, V>> = LinkedHashMap()
    private val columnListener: ColumnListener<R, C, V> = object : ColumnListener<R, C, V> {
        override fun columnChanged(event: ColumnEvent<R, C, V>) {
            dropComputed()
            notifyDataFrameChanged(DataFrameEvent(event.affectedRows, withDependents(setOf(event.affectedColumn)), false))
        }
    }

    init {
        // Not done by ReMappedDataFrame, to which originalDataFrame is still null when it is initialized
        dataFrame.addWeakDataFrameListener(dataFrameListener)
    }

    /** The calculated columns computed for all rows at once ([ComputedColumn]), until anything changes. */
    private val computed = HashMap<C, DataColumn<*>>()

    /** How many times the columns or their values changed. */
    internal var changes = 0
        private set

    private fun dropComputed() {
        computed.clear()
        changes++
    }

    /** The calculated columns being computed, so that one referring to itself is not computed for ever. */
    private val computing = HashSet<C>()

    // The columns computed are dropped on any change of the data frame wrapped (also by originalDataFrameChanged, now
    // that the init above registers the listener of ReMappedDataFrame, which its constructor cannot).
    private val sourceListener = object : DataFrameListener<R, C> {
        override fun dataFrameChanged(event: DataFrameEvent<R, C>) {
            dropComputed()
        }
    }

    /**
     * The values of the [column] by row address: those of the data frame wrapped for an original column, those
     * computed for all rows at once (and kept until a change) for a [ComputedColumn], else null (read cell by cell).
     */
    override fun columnSlice(column: C): ColumnSlice? {
        val c = columns[column] ?: return null
        if (c is WrappedDataFrame<*, *, *>.InternalDataFrameColumn) {
            @Suppress("UNCHECKED_CAST")
            val sourceColumn = (c as WrappedDataFrame<R, C, V>.InternalDataFrameColumn).sourceColumn
            return if (originalDataFrame.rowCount == rowCount) originalDataFrame.columnSlice(sourceColumn) else null
        }
        if (c !is ComputedColumn<*, *, *>) return null
        computed[column]?.let { return ColumnSlice(it, null) }
        if (!computing.add(column)) return null
        try {
            @Suppress("UNCHECKED_CAST")
            val values = (c as ComputedColumn<R, C, V>).computeColumn(this) ?: return null
            computed[column] = values
            return ColumnSlice(values, null)
        } finally {
            computing.remove(column)
        }
    }

    /**
     * A calculated column that can compute its values for all rows at once, faster than row by row: given them as a
     * [ColumnSlice] when they are read at once (operations, writers), kept until the data frame changes.
     */
    interface ComputedColumn<R, C, V> : Column<R, C, V> {
        /** The values of every row, by row address, or null if it cannot compute them at once. */
        fun computeColumn(dataFrame: WrappedDataFrame<R, C, V>): DataColumn<*>?
    }

    override fun getColumnName(column: C): String {
        return columns[column]!!.columnName
    }

    override fun getColumnClass(column: C): KClass<*> {
//        assert columns.containsKey(c): "Column " + c + " doesn't exists";
        val column = columns[column]
        return if (column != null) {
            column.getType(this)
        } else {
//            Logging.getInstance().process(IllegalArgumentException("Column $c doesn't exists"))
            Any::class
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun getValueAt(row: R, column: C): V {
//        assert columns.containsKey(c): "Column " + c + " doesn't exists";
        val column = columns[column]
        return column?.getValue(this, row) as V
    }

    /** As the data frame wrapped for its columns, whether original, renamed or of another data frame; the calculated ones are. */
    override fun isAvailable(column: C): Boolean = when (val c = columns[column]) {
        is WrappedDataFrame<*, *, *>.InternalDataFrameColumn -> @Suppress("UNCHECKED_CAST") originalDataFrame.isAvailable(c.sourceColumn as C)
        is DataFrameColumn<*, *, *> -> c.isAvailable()
        else -> true
    }

    /**
     * The values of columns of the data frame wrapped changed: the columns computed at once dropped, the change passed
     * on, naming the columns that show them under another name too ([addRenamedColumn]), and the calculated ones, which
     * may be computed from any column.
     */
    override fun originalDataFrameChanged(event: DataFrameEvent<R, C>) {
        // The columns computed at once are dropped on any change
        dropComputed()
        val affected = event.affectedColumns
        if (event.isStructureChanged || affected == null) return super.originalDataFrameChanged(event)
        val sources = affected.toSet()
        val all = withDependents(sources)
        if (all.size == sources.size) return super.originalDataFrameChanged(event)
        notifyDataFrameChanged(DataFrameEvent(null, all, false, event.kind))
    }

    /**
     * The [changed] columns and those that change with them: those that show them under another name, and the calculated ones
     * that are computed from them or may be ([Column.computedFrom]), as others may be from these.
     */
    private fun withDependents(changed: Set<C>): Set<C> {
        val all = LinkedHashSet(changed)
        do {
            var more = false
            for (column in columns.values) {
                val changes = when (column) {
                    // by the names of the data frame wrapped, not of this one
                    is WrappedDataFrame<*, *, *>.InternalDataFrameColumn -> column.sourceColumn in changed
                    // of another data frame, whose changes are not followed
                    is DataFrameColumn<*, *, *> -> false
                    else -> column.computedFrom.let { from -> from == null || from.any { it in all } }
                }
                if (changes && all.add(column.key)) more = true
            }
        } while (more)
        return all
    }

    /** The original columns read from the data frame wrapped, if it reads them at once; the calculated ones cell by cell. */
    override fun readColumn(column: C, from: Int, to: Int, into: Array<Any?>): Boolean {
        if (columns[column] is ComputedColumn<*, *, *>) {
            val slice = columnSlice(column) ?: return false
            for (i in from until to) into[i - from] = slice[i]
            return true
        }
        val original = columns[column] as? InternalDataFrameColumn ?: return false
        @Suppress("UNCHECKED_CAST")
        val wrapped = originalDataFrame as? ColumnarDataFrame<C> ?: return false
        return originalDataFrame.rowCount == rowCount && wrapped.readColumn(original.sourceColumn, from, to, into)
    }

    fun addOriginalColumns() {
        dropComputed()
        for (column in dataFrame.columns()) {
//            assert(originalDataFrame.getColumnIndex().contains(column)) { "Column $column doesn't exists" }
//            assert(!columns.containsKey(column)) { "Column $column already exists" }
            keys.add(column)
            columns[column] = InternalDataFrameColumn(column)
        }
        invalidate()
        scheduleUpdate()
    }

    fun addOriginalColumn(vararg columns: C) {
        dropComputed()
        for (column in columns) {
//            assert(originalDataFrame.getColumnIndex().contains(column)) { "Column $column doesn't exists" }
//            assert(!this.columns.containsKey(column)) { "Column $column already exists" }
            keys.add(column)
            this.columns[column] = InternalDataFrameColumn(column)
        }
        invalidate()
        scheduleUpdate()
    }

    fun addRenamedColumn(column: C, name: C, checkExists: Boolean = true) {
        dropComputed()
//        assert(!checkExists || originalDataFrame.getColumnIndex().contains(column)) { "Column $column doesn't exists" }
//        assert(!columns.containsKey(column)) { "Column $column already exists" }
        keys.add(name)
        columns[name] = InternalDataFrameColumn(name, column)
        invalidate()
        scheduleUpdate()
    }

    fun addDerivedColumn(vararg columns: Column<R, C, V>) {
        dropComputed()
        for (column in columns) {
            keys.add(column.key)
            this.columns[column.key] = column
            column.addColumnListener(columnListener)
        }
        invalidate()
        scheduleUpdate()
    }

    fun removeDerivedColumn(vararg columns: Column<R, C, V>) {
        dropComputed()
        for (column in columns) {
            keys.remove(column.key)
            this.columns.remove(column.key)
            column.removeColumnListener(columnListener)
        }
        invalidate()
        scheduleUpdate()
    }

    override var originalDataFrame: DataFrame<R, C, V>
        get() = dataFrame
        set(originalDataFrame) {
            dropComputed()
            dataFrame.removeDataFrameListener(sourceListener)
            dataFrame = originalDataFrame
            dataFrame.addWeakDataFrameListener(sourceListener)
        }

    fun getCalculatedColumnAt(i: Int): Column<*, *, *> {
        return columns[keys[i]]!!
    }

    fun modifyColumn(oldColumn: C, column: Column<R, C, V>) {
        dropComputed()
        columns[oldColumn]!!.removeColumnListener(columnListener)
        keys[keys.indexOf(oldColumn)] = column.key

        // ToDo: Currently the trick is not to remove the old column as name change doesn't propagate well (yet)
//        columns.remove(oldColumn, column);
        columns[oldColumn] = column
        columns[column.key] = column
        column.addColumnListener(columnListener)
        invalidate()
        scheduleUpdate()
    }

    /** A column of a [WrappedDataFrame], which gives the value of each row. */
    interface Column<R, C, V> {
        val key: C

        fun getType(dataFrame: WrappedDataFrame<R, C, V>): KClass<*>
        val columnName: String

        /** The columns that the values are computed from, null if it may be any: a change of theirs is one of this column. */
        val computedFrom: Collection<C>? get() = null

        fun getValue(dataFrame: WrappedDataFrame<R, C, V>, r: R): V
        fun addColumnListener(listener: ColumnListener<R, C, V>)
        fun removeColumnListener(listener: ColumnListener<R, C, V>)
    }

    /** The base of the columns that tell their listeners when their values change. */
    abstract class AbstractColumn<R, C, V> : Column<R, C, V> {
        private val listernersDelegate = sharedLazy { copyOnWriteList<ColumnListener<R, C, V>>() }
        private val listeners: MutableList<ColumnListener<R, C, V>> by listernersDelegate
        override fun addColumnListener(listener: ColumnListener<R, C, V>) {
            listeners.add(listener)
        }

        override fun removeColumnListener(listener: ColumnListener<R, C, V>) {
            listeners.remove(listener)
        }

        protected fun notifyColumnChanged(event: ColumnEvent<R, C, V>) {
            listeners.tellAll { it.columnChanged(event) }
        }
    }

    /** The base of the columns with a name, which is also their key, and a class of values. */
    abstract class NamedTypedColumn<R, V>(override val columnName: String, type: KClass<*>) :
        AbstractColumn<R, String?, V>() {
        private val type: KClass<*>
        override val key: String
            get() = columnName

        override fun getType(dataFrame: WrappedDataFrame<R, String?, V>): KClass<*> {
            return type
        }

        init {
            this.type = type
        }
    }

    /** The base of the calculated columns with a key of any type and a class of values. */
    abstract class DerivedColumn<R, C, V>(override val key: C, type: KClass<*>) :
        Column<R, C, V> {
        private val type: KClass<*>
        private val listernersDelegate = sharedLazy { copyOnWriteList<ColumnListener<R, C, V>>() }
        private val listeners: MutableList<ColumnListener<R, C, V>> by listernersDelegate
        override val columnName: String
            get() = key.toString()

        override fun getType(dataFrame: WrappedDataFrame<R, C, V>): KClass<*> {
            return type
        }

        //        @Override
        //        public V getValue(R row) {
        //            return getValue(DerivedDataFrame.this, row);
        //        }
        //
        //        public abstract V getValue(DerivedDataFrame<R, C, V> dataFrame, R row);
        override fun toString(): String {
            return key.toString()
        }

        override fun addColumnListener(listener: ColumnListener<R, C, V>) {
            listeners.add(listener)
        }

        override fun removeColumnListener(listener: ColumnListener<R, C, V>) {
            listeners.remove(listener)
        }

        init {
            this.type = type
        }
    }

    /** The sum, in each row, of the numbers of some columns of the original data frame. */
    class SumColumn<R, C, V>(column: C, vararg columns: C) :
        DerivedColumn<R, C, V>(column, Number::class) {
        private val columns: Array<out C>
        @Suppress("UNCHECKED_CAST")
        override fun getValue(dataFrame: WrappedDataFrame<R, C, V>, r: R): V {
            var sum: Number? = null
            val orig: DataFrame<R,C,V> = dataFrame.originalDataFrame
            for (c in columns) {
                val value: V = orig.getValueAt(r, c)
                if (value != null && value is Number) {
                    val n = value
                    sum = if (sum == null) {
                        n
                    } else {
                        sum.toDouble() + n.toDouble()
                    }
                }
            }
            return sum as V
        }

        init {
            this.columns = columns
        }
    }

    /** A column of the original data frame ([sourceColumn]), under the key [key]. */
    inner class InternalDataFrameColumn constructor(
        override val key: C,
        internal val sourceColumn: C = key
    ) :
        Column<R, C, V> {
        override fun getType(dataFrame: WrappedDataFrame<R, C, V>): KClass<*> {
            return originalDataFrame.getColumnClass(sourceColumn)
        }

        override val columnName: String
            get() = key.toString()

        override fun getValue(dataFrame: WrappedDataFrame<R, C, V>, r: R): V {
            return originalDataFrame.getValueAt(r, sourceColumn)
        }

        override fun addColumnListener(listener: ColumnListener<R, C, V>) {}
        override fun removeColumnListener(listener: ColumnListener<R, C, V>) {}
    }

    /** A column of another data frame that has the same row keys. The changes of that one are not followed. */
    class DataFrameColumn<R, C, V>(
        private val dataFrame: DataFrame<R, C, V>,
        private val sourceColumn: C,
        override val key: C
    ) :
        Column<R, C, V> {
        constructor(dataFrame: DataFrame<R, C, V>, column: C) : this(dataFrame, column, column) {}

        override fun getType(dataFrame: WrappedDataFrame<R, C, V>): KClass<*> {
            return this.dataFrame.getColumnClass(sourceColumn)
        }

        override val columnName: String
            get() = key.toString()

        override fun getValue(dataFrame: WrappedDataFrame<R, C, V>, r: R): V {
            return this.dataFrame.getValueAt(r, sourceColumn)
        }

        /** Whether the values of the column of the other data frame are there ([DataFrame.isAvailable]). */
        fun isAvailable(): Boolean = dataFrame.isAvailable(sourceColumn)

        override fun addColumnListener(listener: ColumnListener<R, C, V>) {}
        override fun removeColumnListener(listener: ColumnListener<R, C, V>) {}
    }

    /** Is told when the values of a [Column] change. */
    interface ColumnListener<R, C, V> {
        fun columnChanged(event: ColumnEvent<R, C, V>)
    }

    /** The change of the values of a column in some rows. */
    class ColumnEvent<R, C, V>(val affectedRows: Iterable<R>, val affectedColumn: C)

    init {
        dataFrame.addWeakDataFrameListener(sourceListener)
        val recipe: ReMappedRecipe<R, C> = object : ReMappedRecipe<R, C> {
            // Of the data frame there is by now, not of the one given at first
            override fun buildRowIndex(): UniqueIndex<R> {
                return this@WrappedDataFrame.dataFrame.rowIndex
            }

            override fun buildColumnIndex(): UniqueIndex<C> {
                return DefaultUniqueIndex<C>(keys, false)
            }
        }
        setRecipe(recipe)
    }
}
