/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.csv

import org.molap.dataframe.dataFrameOf
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class WriteCSVTest {
    /** The text is in UTF-8, whatever the encoding of the platform (before Java 18 that of the system), without a byte order mark. */
    @Test
    fun utf8WhateverThePlatform() {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(java, "-Dfile.encoding=ISO-8859-1", "-cp", System.getProperty("java.class.path"), WriteAccents::class.java.name)
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val written = process.inputStream.readBytes()
        assertEquals(0, process.waitFor())
        assertContentEquals("ISO-8859-1\n$TEXT".encodeToByteArray(), written)
    }

    /** To a file as to a stream. */
    @Test
    fun toAFile() {
        val file = File.createTempFile("accents", ".csv").apply { deleteOnExit() }
        frame().writeCSV(file)
        assertContentEquals(TEXT.encodeToByteArray(), file.readBytes())
        assertContentEquals(TEXT.encodeToByteArray(), ByteArrayOutputStream().also { frame().writeCSV(it) }.toByteArray())
    }

    /** What [utf8WhateverThePlatform] runs in another Java: writes the encoding of the platform, then the CSV. */
    object WriteAccents {
        @JvmStatic
        fun main(args: Array<String>) {
            println(java.nio.charset.Charset.defaultCharset())
            // Not a PrintStream, which has an encoding of its own
            frame().writeCSV(System.out.buffered())
        }
    }

    private companion object {
        const val TEXT = "\u00E4\n\u00E9\u4E2D\n"

        fun frame() = dataFrameOf("\u00E4")("\u00E9\u4E2D")
    }
}
