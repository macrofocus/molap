/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.convert

/**
 * Converts a column of dates, with or without a time, to instants ([ToInstantTypeConverter]).
 *
 * @author Luc Girardin
 */
class InstantAutoConverter : AutoConverter {
    override fun convert(
        input: TypeConverter.Input,
        output: TypeConverter.Output
    ): Boolean {
        var fireEvent = false

        val toInstantTypeConverter: ToInstantTypeConverter = ToInstantTypeConverter()

        if (toInstantTypeConverter.isConvertable(input)) {
            output.setType(toInstantTypeConverter.convert(input, output))
            fireEvent = true
        }
        return fireEvent
    }
}
