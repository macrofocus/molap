/*
 * Copyright (c) 2020 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/**
 * An event that characterizes a change in a data frame.
 *
 * @param R the type of row keys
 * @param C the type of column keys
 * @author Luc Girardin
 */
class DataFrameEvent<R, C>
/**
 *
 * @param affectedRows the affected rows
 * @param affectedColumns the affected columns
 * @param structureChanged true if the rows or columns of the data frame have changed; false if only the data have change.
 * @param kind what changed, for the listeners that can follow it rather than start again (`Changed` by default: anything)
 */(
    /**
     * Returns the rows that have been affected by the change.
     *
     * @return the modified rows
     */
    val affectedRows: Iterable<R>?,
    /**
     * Returns the columns that have been affected by the change.
     *
     * @return the modified columns
     */
    val affectedColumns: Iterable<C>?,
    val isStructureChanged: Boolean,
    val kind: Kind = Kind.Changed,
) {
    /** What changed, so that derived results can be updated rather than computed again (live data). */
    enum class Kind {
        /** Anything: the listeners compute again what they derive. */
        Changed,

        /** Rows added at the end, the [affectedRows] (the rows before unchanged): a structure change. */
        Appended,

        /** Values of the [affectedRows] in the [affectedColumns] (all if null) changed, the rows the same. */
        Updated,

        /**
         * The first rows removed (the oldest, a window of live data kept): [affectedRows] are their numbers before,
         * from 0; the rows after them renumbered from 0. A structure change.
         */
        Removed,
    }

    override fun toString(): String = "DataFrameEvent(kind=$kind, structureChanged=$isStructureChanged, rows=${affectedRows?.count()}, columns=$affectedColumns)"
}