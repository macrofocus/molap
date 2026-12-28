/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalTime::class)

package org.molap.datetime

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/**
 * Throttle processing to one event per minute, accounting for processing time
 */
public suspend fun <T>  rateLimit(timeBetweenEvents: Duration = 1.minutes, function: suspend () -> T): T {
    val startTime: Instant = Clock.System.now() // Record the start time

    val t = function()

    // Calculate the remaining delay
    val elapsedTime = Clock.System.now() - startTime
    val remainingDelayMillis = timeBetweenEvents.inWholeMilliseconds - elapsedTime.inWholeMilliseconds

    // Delay for the remaining time if needed
    if (remainingDelayMillis > 0) {
        delay(remainingDelayMillis)
    }

    return t
}

/** The values of this flow, at least [timeBetweenEvents] apart: the time taken to process one is part of it. */
public fun <T> Flow<T>.rateLimit(timeBetweenEvents: Duration = 1.minutes): Flow<T> = flow {
    collect { value ->
        val startTime: Instant = Clock.System.now() // Record the start time

        emit(value)

        // Calculate the remaining delay
        val elapsedTime = Clock.System.now() - startTime
        val remainingDelayMillis = timeBetweenEvents.inWholeMilliseconds - elapsedTime.inWholeMilliseconds

        // Delay for the remaining time if needed
        if (remainingDelayMillis > 0) {
            delay(remainingDelayMillis)
        }
    }
}
