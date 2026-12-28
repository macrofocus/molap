/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.subset

/**
 * Runs the reduction of a [SubsetDataFrame]'s dimensions in steps ([SubsetDataFrame.setExecutor]), between the events of
 * a user interface for example, rather than all at once.
 *
 * @author Luc Girardin
 */
interface UpdateExecutor {
    /** Runs [command] step by step until its [Command.execute] returns false; what is returned cancels the rest. */
    fun scheduleIncremental(command: Command): Cancelable?

    /** One step; returns whether there are more. */
    fun interface Command {
        /** Runs the step; returns whether there are more. */
        fun execute(): Boolean
    }

    /** What is left of a [Command] that is being run, which can be cancelled. */
    interface Cancelable {
        /** Whether it was cancelled. */
        val isCancelled: Boolean
        /** Cancels the steps that are left. */
        fun cancel()
    }
}
