/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.parquet

import org.molap.serialization.JavaColor
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.URL
import java.util.Date
import kotlin.reflect.KClass
import kotlin.time.Instant

/**
 * The values of the desktop applications and of the procedures of the JVM: java.awt.Color, URLs and files, images,
 * java.util.Date and the java.time types (to the kotlinx-datetime ones and kotlin.time.Instant), BigDecimal and
 * BigInteger (to doubles). java.awt is reached by name, so that the JVMs without it (Android) never load it.
 */
internal actual object PlatformValues {
    private const val COLOR = "java.awt.Color"
    private const val IMAGE = "java.awt.Image"
    private const val RENDERED_IMAGE = "java.awt.image.RenderedImage"

    actual fun commonClass(kClass: KClass<*>): KClass<*>? {
        val c = kClass.java
        return when {
            isA(c, COLOR) -> JavaColor::class
            URL::class.java.isAssignableFrom(c) || URI::class.java.isAssignableFrom(c) || File::class.java.isAssignableFrom(c) -> String::class
            Date::class.java.isAssignableFrom(c) -> Instant::class
            c == java.time.Instant::class.java || java.time.ZonedDateTime::class.java == c || java.time.OffsetDateTime::class.java == c -> Instant::class
            c == java.time.LocalDateTime::class.java -> kotlinx.datetime.LocalDateTime::class
            c == java.time.LocalDate::class.java -> kotlinx.datetime.LocalDate::class
            c == java.time.LocalTime::class.java -> kotlinx.datetime.LocalTime::class
            java.math.BigDecimal::class.java.isAssignableFrom(c) || java.math.BigInteger::class.java.isAssignableFrom(c) -> Double::class
            isA(c, IMAGE) || isA(c, RENDERED_IMAGE) -> ByteArray::class
            else -> null
        }
    }

    /** Whether the values of a class are platform values to convert, by class (the hierarchy is walked once). */
    private val platform = java.util.concurrent.ConcurrentHashMap<Class<*>, Boolean>()

    actual fun commonValue(value: Any): Any {
        when (value) {
            is Double, is Int, is Long, is Float, is Short, is Byte, is String, is Boolean, is ByteArray, is Char -> return value
            else -> {}
        }
        val c = value.javaClass
        if (!platform.computeIfAbsent(c) { commonClass(it.kotlin) != null }) return value
        return when {
            value is URL || value is URI -> value.toString()
            value is File -> value.path
            value is Date -> Instant.fromEpochMilliseconds(value.time)
            value is java.time.Instant -> Instant.fromEpochSeconds(value.epochSecond, value.nano)
            value is java.time.ZonedDateTime -> value.toInstant().let { Instant.fromEpochSeconds(it.epochSecond, it.nano) }
            value is java.time.OffsetDateTime -> value.toInstant().let { Instant.fromEpochSeconds(it.epochSecond, it.nano) }
            value is java.time.LocalDateTime -> kotlinx.datetime.LocalDateTime(value.year, value.monthValue, value.dayOfMonth, value.hour, value.minute, value.second, value.nano)
            value is java.time.LocalDate -> kotlinx.datetime.LocalDate(value.year, value.monthValue, value.dayOfMonth)
            value is java.time.LocalTime -> kotlinx.datetime.LocalTime(value.hour, value.minute, value.second, value.nano)
            value is java.math.BigDecimal || value is java.math.BigInteger -> (value as Number).toDouble()
            isA(c, COLOR) -> JavaColor(c.getMethod("getRGB").invoke(value) as Int)
            isA(c, RENDERED_IMAGE) -> png(value)
            else -> value
        }
    }

    /** Whether [c] is the class [name] or one of its subclasses. */
    private fun isA(c: Class<*>, name: String): Boolean {
        var k: Class<*>? = c
        while (k != null) {
            if (k.name == name) return true
            if (k.interfaces.any { it.name == name }) return true
            k = k.superclass
        }
        return false
    }

    private fun png(image: Any): ByteArray {
        val imageIO = Class.forName("javax.imageio.ImageIO")
        val renderedImage = Class.forName(RENDERED_IMAGE)
        val out = ByteArrayOutputStream()
        imageIO.getMethod("write", renderedImage, String::class.java, java.io.OutputStream::class.java).invoke(null, image, "png", out)
        return out.toByteArray()
    }
}
