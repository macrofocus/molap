/*
 * Copyright (c) 2022 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import org.molap.dataframe.DataFrame

/**
 * Writes data frames in a format of its own.
 *
 * @author Luc Girardin
 */
interface DataFrameExport {
    /** Writes the [dataFrame]. */
    fun <R,C,V>  write(dataFrame: DataFrame<R,C,V> )

    /** Ends the writing, and closes what is written to. */
    fun close()
}