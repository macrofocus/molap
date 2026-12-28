/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.io.FileSource
import org.molap.io.runNow
import org.molap.dataframe.DataFrame
import org.molap.dataframe.SegmentedDataFrame
import java.io.File

/**
 * The history of live data in Parquet files: a segment read from [file], its columns
 * read when used.
 */
@Suppress("UNCHECKED_CAST")
fun parquetSegment(file: File): DataFrame<Int, String, Any?> = runNow { ParquetDataFrame.open(FileSource(file.toPath())) }

/**
 * A segment of the rows of [file] whose [column] may be between [min] and [max]: only
 * the row groups whose statistics overlap the range are read (for a time column, epoch milliseconds); null when none
 * does (the file can be skipped).
 */
fun parquetSegment(file: File, column: String, min: Comparable<*>?, max: Comparable<*>?): DataFrame<Int, String, Any?>? {
    val parquet = runNow { ParquetFile.open(FileSource(file.toPath())) }
    val groups = parquet.rowGroupsOverlapping(column, min, max)
    if (groups.isEmpty()) {
        parquet.close()
        return null
    }
    return ParquetDataFrame.of(parquet, rowGroups = groups.takeIf { it.size < parquet.metadata.rowGroups.size })
}

/**
 * Moves the tail of [this] into a new Parquet file in [folder], named by [name] (from the number of the segment), read
 * back as the new segment; returns the file.
 */
fun SegmentedDataFrame<String>.flushToParquet(folder: File, name: (Int) -> String = { "part-%05d.parquet".format(it) }): File? {
    if (tail.rowCount == 0) return null
    folder.mkdirs()
    val file = File(folder, name(segments.size))
    flush { rows ->
        rows.writeParquet(file)
        parquetSegment(file)
    }
    return file
}
