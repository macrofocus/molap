/*
 * Copyright (c) 2016 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.convert

/**
 * Converts the texts of a column to the first type that all of them can be read as: integers (Int, Long if one does not
 * fit), decimals (integers too large for a Long too), booleans, dates or geometries. A column whose values share a class takes it as its type.
 *
 * @author Luc Girardin
 */
class BasicAutoConverter : AutoConverter {
    override fun convert(
        input: TypeConverter.Input,
        output: TypeConverter.Output
    ): Boolean {
        var fireEvent = false

        val toCommonTypeConverter: ToCommonTypeConverter = ToCommonTypeConverter()
        val toDoubleTypeConverter: ToDoubleTypeConverter = ToDoubleTypeConverter()
        val toIntegerTypeConverter: ToIntegerTypeConverter =
            ToIntegerTypeConverter()
        val toLongTypeConverter: ToLongTypeConverter = ToLongTypeConverter()
        val toDateTypeConverter : ToDateTypeConverter = ToDateTypeConverter();
        val toBooleanTypeConverter: ToBooleanTypeConverter =
            ToBooleanTypeConverter()

        //        ToURLTypeConverter toURLTypeConverter = new ToURLTypeConverter();
        val toGeometryTypeConverter : ToGeometryTypeConverter = ToGeometryTypeConverter();
//        ToByteArrayTypeConverter toByteArrayTypeConverter = new ToByteArrayTypeConverter();
//        ToColorTypeConverter toColorTypeConverter = new ToColorTypeConverter();

        if (toCommonTypeConverter.isConvertable(input)) {
            output.setType(toCommonTypeConverter.common)
            fireEvent = true
        } else {
            output.setType(input.getType())
        }

        if (toDoubleTypeConverter.isConvertable(input)) {
            if (toIntegerTypeConverter.isConvertable(input)) {
                output.setType(toIntegerTypeConverter.convert(input, output))
            } else if (toLongTypeConverter.isConvertable(input)) {
                output.setType(toLongTypeConverter.convert(input, output))
            } else {
                output.setType(toDoubleTypeConverter.convert(input, output))
            }
            fireEvent = true
        } else {
            if (toBooleanTypeConverter.isConvertable(input)) {
                output.setType(toBooleanTypeConverter.convert(input, output))
                fireEvent = true
            } else {
                if (toDateTypeConverter.isConvertable(input)) {
                    output.setType(toDateTypeConverter.convert(input, output));
                    fireEvent = true;
//                } else if (toURLTypeConverter.isConvertable(input)) {
//                    output.setType(toURLTypeConverter.convert(input, output));
//                    fireEvent = true;
                } else if (toGeometryTypeConverter.isConvertable(input)) {
                    output.setType(toGeometryTypeConverter.convert(input, output));
                    fireEvent = true;
//                } else if (toByteArrayTypeConverter.isConvertable(input)) {
//                    output.setType(toByteArrayTypeConverter.convert(input, output));
//                    fireEvent = true;
//                } else if (toColorTypeConverter.isConvertable(input)) {
//                    output.setType(toColorTypeConverter.convert(input, output));
//                    fireEvent = true;
                }
            }
        }
        return fireEvent
    }
}
