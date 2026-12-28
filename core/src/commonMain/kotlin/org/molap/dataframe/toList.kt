/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/** A list of what [transform] makes of each row, called with its key on this data frame. */
fun <R, C, O> DataFrame<R, C, Any?>.toList(
    transform: DataFrame<R, C, Any?>.(R) -> O
): List<O> {
    return rows().map { row ->
        transform(row) // `this` refers to the DataFrame
    }
}
