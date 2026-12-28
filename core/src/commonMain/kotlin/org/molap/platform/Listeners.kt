/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.platform

/**
 * Tells each of these listeners of a change, those after one that fails too: the first exception is thrown at the end, to
 * who made the change. An error is thrown at once and nothing more is told: that of a full stack, which listeners that
 * change each other's model for ever fill, would come again from each of those left, at every level.
 */
internal inline fun <L> List<L>.tellAll(tell: (L) -> Unit) {
    var failure: Exception? = null
    for (listener in this) {
        try {
            tell(listener)
        } catch (e: Exception) {
            if (failure == null) failure = e
        }
    }
    failure?.let { throw it }
}
