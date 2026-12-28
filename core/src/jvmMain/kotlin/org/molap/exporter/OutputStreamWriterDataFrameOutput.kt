/*
 * Copyright (c) 2022 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import java.io.OutputStreamWriter

/**
 * Writes to an [OutputStreamWriter], which it closes.
 *
 * @author Luc Girardin
 */
class OutputStreamWriterDataFrameOutput(private val writer: OutputStreamWriter) : DataFrameOutput {
    override fun write(value: String) {
        writer.write(value)
    }

    override fun close() {
        writer.flush()
        writer.close()
    }
}