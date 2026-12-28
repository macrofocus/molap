/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.ByteArraySink
import org.molap.io.ByteArraySource
import org.molap.io.RandomAccessSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.molap.dataframe.AbstractDataFrame
import org.molap.dataframe.DataFrameEvent
import org.molap.dataframe.DataFrameListener
import org.molap.dataframe.WrappedDataFrame
import org.molap.index.DefaultUniqueIndex
import org.molap.index.IntegerRangeUniqueIndex
import org.molap.index.UniqueIndex
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An asynchronous source (as HTTP is): each read suspends, and is counted. */
class AsyncSource(private val source: RandomAccessSource) : RandomAccessSource {
    var reads = 0
    override val size: Long get() = source.size
    override suspend fun read(offset: Long, length: Int): ByteArray {
        reads++
        yield()
        return source.read(offset, length)
    }
}

private class Numbers(private val rows: Int, private val columns: Int) : AbstractDataFrame<Int, String, Any?>() {
    override val rowIndex: UniqueIndex<Int> = IntegerRangeUniqueIndex(0, rows - 1)
    override val columnIndex: UniqueIndex<String> = DefaultUniqueIndex(*Array(columns) { "c$it" })
    override fun getRowClass(row: Int): KClass<*> = Any::class
    override fun getColumnClass(column: String): KClass<*> = Double::class
    override fun getValueAt(row: Int, column: String): Any? = row * (columnIndex.getAddress(column) + 1) * 0.5
}

/** The columns of a Parquet data frame on an asynchronous source, read when asked for or in the background. */
class LazyLoadingTest {
    private fun bytes() = ByteArraySink().also { Numbers(10_000, 6).writeParquet(it) }.toByteArray()

    @Test
    fun columnsAskedForAreAnnouncedOnceRead() = runTest {
        val source = AsyncSource(ByteArraySource(bytes()))
        val frame = ParquetDataFrame.open(source, this)
        val events = ArrayList<DataFrameEvent<Int, String>>()
        frame.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                events += event
            }
        })
        // Read on demand: c1 first, the others not
        frame.load(listOf("c1"))
        assertEquals(1000.0, frame.getValueAt(1000, "c1"))
        assertTrue(events.isEmpty())
        // Asked for before it is read: null, read in the background, then announced
        assertNull(frame.getValueAt(10, "c4"))
        frame.loadInBackground()!!.join()
        assertTrue(frame.columns().all { frame.isLoaded(it) })
        assertEquals(10 * 5 * 0.5, frame.getValueAt(10, "c4"))
        // One event, for the column asked for only
        assertEquals(listOf(listOf("c4")), events.map { it.affectedColumns?.toList() })
    }

    /** A document saved while its columns are read in the background: they are read (waited for) first, then written. */
    @Test
    fun savedWhileReadInTheBackground() = runTest {
        val source = AsyncSource(ByteArraySource(bytes()))
        val frame = ParquetDataFrame.open(source, this)
        frame.load(listOf("c1"))
        frame.loadInBackground()
        // As the applications hold it
        val wrapped = WrappedDataFrame(frame).also { it.addOriginalColumns() }
        // Written now, the columns still being read would be missing: refused
        assertFailsWith<IllegalStateException> { wrapped.writeParquet(ByteArraySink()) }
        val reads = source.reads
        wrapped.loadAllColumns()
        // The background reading waited for (one or two merged reads), not each column read again
        assertTrue(source.reads - reads in 1..2, "${source.reads - reads} reads")
        val written = runNowRead(ByteArraySink().also { wrapped.writeParquet(it) }.toByteArray())
        for (c in 0 until 6) for (row in listOf(0, 4321, 9999)) assertEquals(row * (c + 1) * 0.5, written.getValueAt(row, "c$c"))
    }

    /**
     * A value changed in a column not read yet is refused, rather than the column filled with missing values and taken
     * as read; once read, the change is kept with the other values.
     */
    @Test
    fun editedBeforeItIsRead() = runTest {
        val frame = ParquetDataFrame.open(AsyncSource(ByteArraySource(bytes())), this)
        assertFailsWith<IllegalStateException> { frame.setValueAt(10, "c2", 42.0) }
        assertFalse(frame.isLoaded("c2"))
        frame.load(listOf("c2"))
        frame.setValueAt(10, "c2", 42.0)
        assertEquals(42.0, frame.getValueAt(10, "c2"))
        assertEquals(11 * 3 * 0.5, frame.getValueAt(11, "c2"))
    }

    /** Whether a column has arrived, told by the data frame and by those wrapping it, as the applications hold it. */
    @Test
    fun availability() = runTest {
        val frame = ParquetDataFrame.open(AsyncSource(ByteArraySource(bytes())), this)
        val wrapped = WrappedDataFrame(frame).also { it.addOriginalColumns() }
        val events = ArrayList<List<String>?>()
        wrapped.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                events += event.affectedColumns?.toList()
            }
        })
        frame.load(listOf("c0"))
        assertTrue(wrapped.isAvailable("c0"))
        assertEquals(listOf("c1", "c2", "c3", "c4", "c5"), frame.unavailableColumns)
        // Asking is wanting: c3 is read (in the scope) and announced, though its values were not asked for
        assertFalse(wrapped.isAvailable("c3"))
        // Decoded on Dispatchers.Default, then announced in the scope of the test
        var waited = 0
        while (events.isEmpty() && waited++ < 5000) {
            testScheduler.advanceUntilIdle()
            if (events.isEmpty()) withContext(Dispatchers.Default) { delay(1) }
        }
        assertTrue(wrapped.isAvailable("c3"))
        assertEquals<List<List<String>?>>(listOf(listOf("c3")), events)
        assertFalse(frame.isAvailable("c5"))
        // A synchronous source has every column available, read when used
        val synchronous = runNowRead(bytes())
        assertTrue(synchronous.isAvailable("c5"))
        assertFalse(synchronous.isLoaded("c5"))
    }

    /**
     * The columns read in the background in batches, each announced once read: those asked for meanwhile first, so that
     * a column a view shows does not wait for all the others.
     */
    @Test
    fun columnsAskedForAreReadFirstInTheBackground() = runTest {
        val bytes = ByteArraySink().also { Numbers(10_000, 12).writeParquet(it) }.toByteArray()
        val frame = ParquetDataFrame.open(AsyncSource(ByteArraySource(bytes)), this)
        val order = ArrayList<String>()
        frame.addDataFrameListener(object : DataFrameListener<Int, String> {
            override fun dataFrameChanged(event: DataFrameEvent<Int, String>) {
                event.affectedColumns?.forEach { order += it }
            }
        })
        // A batch of one column of 10,000 doubles (80 KB) at a time, started (not run yet: the scope is the test's) before
        // the columns are asked for, so that it reads them all (a column asked for before would be read on its own,
        // concurrently on Dispatchers.Default, and announced in whichever order the decoding ends)
        val job = frame.loadInBackground(batchBytes = 1)!!
        // Every column asked for, in turn (a table showing them), but c11 first, then the others
        assertNull(frame.getValueAt(0, "c11"))
        for (c in 0 until 11) assertNull(frame.getValueAt(0, "c$c"))
        job.join()
        assertEquals(listOf("c11") + (0 until 11).map { "c$it" }, order)
        assertEquals((0 until 12).map { "c$it" }.toSet(), order.toSet())
        assertEquals(12, order.size)
    }

    private fun runNowRead(bytes: ByteArray): ParquetDataFrame = org.molap.io.runNow { ParquetDataFrame.open(ByteArraySource(bytes)) }
}
