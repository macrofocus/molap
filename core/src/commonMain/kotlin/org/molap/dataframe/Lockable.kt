/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.dataframe

/**
 * A data frame changed on one thread (a producer of live data) and read on another (the user interface): [locked] runs a
 * reading that must not see it change halfway, the changes waiting meanwhile (on the JVM; at once elsewhere).
 *
 * @author Luc Girardin
 */
interface Lockable {
    /** Runs the [block] while the data frame does not change, and returns its result. */
    fun <T> locked(block: () -> T): T
}
