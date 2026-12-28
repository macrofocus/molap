/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import kotlin.reflect.KClass

/**
 * The values of a platform that the data frames of its applications hold and that have a common equivalent, converted
 * before being written: on the JVM, java.awt.Color to [org.molap.serialization.JavaColor], java.net.URL and
 * java.io.File to text, java.util.Date to Instant, images to the bytes of their PNG.
 *
 * @author Luc Girardin
 */
internal expect object PlatformValues {
    /** The common class of the values of [kClass], or null if it is not a platform class. */
    fun commonClass(kClass: KClass<*>): KClass<*>?

    /** The common equivalent of [value], or [value] itself. */
    fun commonValue(value: Any): Any
}
