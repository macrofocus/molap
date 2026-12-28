/*
 * Copyright (c) 2022 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

/**
 * Where a [DataFrameWriter] writes its text.
 *
 * @author Luc Girardin
 */
interface DataFrameOutput {
    /** Writes the text [value]. */
    fun write(value: String)

    /** Ends the writing. */
    fun close()
}