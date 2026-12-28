/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

/**
 * Defers the updates of a [SubsetDataFrame] ([SubsetDataFrame.setTimer]) or of a [Dimension] ([Dimension.updateTimer]):
 * each change [restart]s it, and when it fires its listeners update once for all the changes since (while a range
 * slider is dragged, say), rather than after each of them.
 *
 * @author Luc Girardin
 */
interface UpdateTimer {
    /** Starts the delay, from the beginning if it is already running. */
    fun restart()
    /** Has the [listener] told when the delay is over. */
    fun addTimerListener(listener: UpdateTimerListener)
    /** No longer tells the [listener]. */
    fun removeTimerListener(listener: UpdateTimerListener)
}

/**
 * Told when an [UpdateTimer] fires.
 *
 * @author Luc Girardin
 */
fun interface UpdateTimerListener {
    /** The delay is over. */
    fun timerTriggered()
}
