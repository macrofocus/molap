/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json

import org.molap.dataframe.DataFrame

actual fun DataFrame.Companion.readJson(json: String): DataFrame<Int, String, Any?> {
    return JsonElementDataFrame.parse(json)
}
