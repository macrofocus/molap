/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import kotlin.reflect.KClass

/** Common values only, as in the browser. */
internal actual object PlatformValues {
    actual fun commonClass(kClass: KClass<*>): KClass<*>? = null

    actual fun commonValue(value: Any): Any = value
}
