/*
 * Copyright (c) 2025 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.series

/**
 * The base of the time series: the time of a key in each [TimeSeries.TimeMode].
 *
 * @author Luc Girardin
 */
abstract class AbstractTimeSeries<K, V> : AbstractSeries<K, V>(), TimeSeries<K, V> {
    override fun getTime(mode: TimeSeries.TimeMode, key: K): Long {
        return when (mode) {
            TimeSeries.TimeMode.Absolute -> getAbsoluteTime(key)
            TimeSeries.TimeMode.Relative -> getRelativeTime(key)
            TimeSeries.TimeMode.Sequential -> getSequantialTime(key)
        }
    }
}
