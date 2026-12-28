/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.json

import org.molap.dataframe.DataFrame

/** Reads a JSON array of objects (or an object with such an array as `data`), one row per object and one column per key. */
expect fun DataFrame.Companion.readJson(json: String): DataFrame<Int, String, Any?>
