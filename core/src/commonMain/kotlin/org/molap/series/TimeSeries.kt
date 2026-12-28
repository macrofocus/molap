/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.series

/**
 * A [Series] whose keys each have a time, in milliseconds.
 *
 * @author Luc Girardin
 */
interface TimeSeries<K, V> : Series<K, V> {
    /**
     * How the time of a key is given: since the epoch, since the first time of the series, or as the position of the
     * key.
     */
    enum class TimeMode {
        Absolute, Relative, Sequential
    }

    /** The time of the [key], as the [mode] says. */
    fun getTime(mode: TimeMode, key: K): Long

    /** The time of the [key], in milliseconds from 1970-01-01T00:00 UTC. */
    fun getAbsoluteTime(key: K): Long

    /** The time of the [key], in milliseconds from the [minTime]. */
    fun getRelativeTime(key: K): Long

    /** The position of the [key], in place of its time. */
    fun getSequantialTime(key: K): Long

    /** The first time, in milliseconds from 1970-01-01T00:00 UTC. */
    val minTime: Long

    /** The last time, in milliseconds from 1970-01-01T00:00 UTC. */
    val maxTime: Long
}