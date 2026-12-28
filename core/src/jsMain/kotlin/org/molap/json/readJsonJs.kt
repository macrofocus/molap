/*
 * Copyright (c) 2024 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json

import org.molap.dataframe.DataFrame
import org.molap.dataframe.JsonDataFrame

actual fun DataFrame.Companion.readJson(json: String): DataFrame<Int, String, Any?> {
    // An array of objects, or an object with such an array as "data"
    return readJson(JSON.parse<Any?>(json))
}

/** The data frame of a JSON text, of an array of objects, or of an object with such an array as `data`. */
fun DataFrame.Companion.readJson(json: Any?): DataFrame<Int, String, Any?> {
    if(json is String) {
        return JsonDataFrame(json)
    } else if(json is Array<*>) {
        return JsonDataFrame(json.unsafeCast<Array<Any?>>())
    } else {
        return JsonDataFrame((json.asDynamic().data as Array<Any?>))
    }
}
