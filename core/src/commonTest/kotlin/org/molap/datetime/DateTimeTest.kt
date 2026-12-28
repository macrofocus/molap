/*
 * Copyright (c) 2025 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.datetime

import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class DateTimeTest {
    @Test
    fun endOf5MinutesIntervalTest() = runTest {
        assertEquals(Instant.parse("2025-02-14T05:05:00Z").toLocalDateTime(TimeZone.UTC), Instant.parse("2025-02-14T05:00:00Z").toLocalDateTime(TimeZone.UTC).endOf5MinutesInterval())
        assertEquals(Instant.parse("2025-02-14T05:05:00Z").toLocalDateTime(TimeZone.UTC), Instant.parse("2025-02-14T05:04:59.999Z").toLocalDateTime(TimeZone.UTC).endOf5MinutesInterval())
        assertEquals(Instant.parse("2025-02-14T06:00:00Z").toLocalDateTime(TimeZone.UTC), Instant.parse("2025-02-14T05:55:00Z").toLocalDateTime(TimeZone.UTC).endOf5MinutesInterval())
        assertEquals(Instant.parse("2025-02-15T00:00:00Z").toLocalDateTime(TimeZone.UTC), Instant.parse("2025-02-14T23:59:59Z").toLocalDateTime(TimeZone.UTC).endOf5MinutesInterval())
    }
}
