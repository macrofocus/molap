/*
 * Copyright (c) 2024 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

import kotlinx.io.Sink
import kotlinx.io.writeString

/**
 * Writes to a [Sink], which it leaves open.
 *
 * @author Luc Girardin
 */
class SinkDataFrameOutput(private val sink: Sink) : DataFrameOutput {
    override fun write(value: String) {
        sink.writeString(value)
    }

    override fun close() {
    }
}