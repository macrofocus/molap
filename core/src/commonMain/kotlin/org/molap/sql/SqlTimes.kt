/*
 * Copyright (c) 2027 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.sql

import kotlin.reflect.KClass

/** The operand of a comparison whose tokens end before [end], to be compared as a value of the class [type]: one of TIME_CLASSES. */
internal class TimeOperand(val end: Int, val type: KClass<*>)
