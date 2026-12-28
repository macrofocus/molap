/*
 * Copyright (c) 2022 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.exporter

/**
 * Writes to a [StringBuilder].
 *
 * @author Luc Girardin
 */
class StringDataFrameOutput(private val stringBuilder: StringBuilder) : DataFrameOutput {
    override fun write(value: String) {
        stringBuilder.append(value)
    }

    override fun close() {
    }
}