/*
 * Copyright (c) 2024 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:JvmName("DataFrameJson")

package org.molap.json

import org.molap.dataframe.DataFrame
import org.molap.dataframe.JsonDataFrame
import java.io.File
import java.io.InputStream

actual fun DataFrame.Companion.readJson(json: String): DataFrame<Int, String, Any?> {
    return JsonDataFrame(json)
}

/** The rows of the [file], in UTF-8: an array of objects, or an object with such an array as "data". */
fun DataFrame.Companion.readJson(file: File): DataFrame<Int, String, Any?> {
    val inputStream = file.inputStream()
    val dataFrame = readJson(inputStream)
    inputStream.close()
    return dataFrame
}

/** The rows of the [inputStream], as those of a file. */
fun DataFrame.Companion.readJson(inputStream: InputStream): DataFrame<Int, String, Any?> {
    return readJson(inputStream.bufferedReader().readText())
}
