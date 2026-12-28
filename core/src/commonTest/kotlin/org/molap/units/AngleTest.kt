/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.units

import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals

class AngleTest {
    @Test
    fun conversionTest() {
        assertEquals((180.0.Degree + PI.into(Angle.Radian)).into(Angle.Radian).amount, PI * 2.0)

        assertEquals(90.0.Degree.into(Angle.Radian).amount, 90.0 * (PI / 180.0))
    }
}
