/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.compression

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/** Inputs for the codecs: text, and columns as in the PLAIN pages of Parquet files (little-endian). */
object TestData {
    private const val PYTHON_LIB = "/opt/homebrew/anaconda3/lib/python3.14"

    /**
     * A Python that imports pyarrow (run with -I), first that of the virtual environment ~/.venvs/pyarrow, for the tests comparing with the reference implementations;
     * null when there is none, and those tests are skipped.
     */
    val pyarrowPython: String? by lazy {
        // PYARROW_PYTHON: a Python with pyarrow elsewhere (a virtual environment of the session)
        listOfNotNull(System.getenv("PYARROW_PYTHON"), System.getProperty("user.home") + "/.venvs/pyarrow/bin/python3", "/opt/homebrew/anaconda3/bin/python3", "/opt/homebrew/bin/python3", "/usr/local/bin/python3", "/usr/bin/python3").firstOrNull { python ->
            File(python).canExecute() && runCatching {
                val process = ProcessBuilder(python, "-I", "-c", "import pyarrow").redirectErrorStream(true).start()
                val _ = process.inputStream.readBytes()
                process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS) && process.exitValue() == 0
            }.getOrDefault(false)
        }.also { if (it == null) println("pyarrow not found: the tests using it are skipped") }
    }

    /** About 3 MB of text: Python's documentation topics (prose), then modules of its standard library (code). */
    val text: ByteArray by lazy {
        val files = mutableListOf(File("$PYTHON_LIB/pydoc_data/topics.py"))
        files += File(PYTHON_LIB).listFiles { f -> f.isFile && f.name.endsWith(".py") }.orEmpty().sortedBy { it.name }
        val out = java.io.ByteArrayOutputStream()
        for (f in files) {
            if (out.size() >= 3_000_000) break
            if (f.exists()) out.write(f.readBytes())
        }
        if (out.size() < 1_000_000) out.write(syntheticText(3_000_000))
        out.toByteArray()
    }

    /** Pseudo-English from a small vocabulary, when no real text is found. */
    fun syntheticText(size: Int, seed: Int = 1): ByteArray {
        val words = "the of and to in is that for it as was with be by on not he this are or his from at which but have an they you were her she there one all we their can has been if more when will would who so no".split(' ')
        val random = Random(seed)
        val sb = StringBuilder()
        while (sb.length < size) {
            sb.append(words[(random.nextDouble().let { it * it } * words.size).toInt()])
            sb.append(if (random.nextInt(12) == 0) ".\n" else " ")
        }
        return sb.substring(0, size).encodeToByteArray()
    }

    fun random(size: Int, seed: Int = 2): ByteArray = Random(seed).nextBytes(size)

    fun doubles(values: DoubleArray): ByteArray {
        val buffer = ByteBuffer.allocate(values.size * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (v in values) buffer.putDouble(v)
        return buffer.array()
    }

    fun ints(values: IntArray): ByteArray {
        val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in values) buffer.putInt(v)
        return buffer.array()
    }

    /** A column of 1M doubles taking 12 distinct values (prices). */
    val fewDoubles: ByteArray by lazy {
        val random = Random(3)
        val distinct = DoubleArray(12) { 9.95 + it * 2.5 }
        doubles(DoubleArray(1_000_000) { distinct[random.nextInt(distinct.size)] })
    }

    /** A column of 1M uniformly random doubles in [0, 1). */
    val randomDoubles: ByteArray by lazy {
        val random = Random(4)
        doubles(DoubleArray(1_000_000) { random.nextDouble() })
    }

    /** A column of 1M measurements with 2 decimals, as in a survey or sensor data. */
    val roundedDoubles: ByteArray by lazy {
        val random = Random(5)
        doubles(DoubleArray(1_000_000) { kotlin.math.round((20.0 + random.nextDouble() * 15.0) * 100) / 100 })
    }

    /** A column of 1M ints: identifiers, small counts and years mixed. */
    val ints: ByteArray by lazy {
        val random = Random(6)
        ints(IntArray(1_000_000) { i -> when (i % 3) { 0 -> 100_000 + i; 1 -> random.nextInt(50); else -> 1950 + random.nextInt(70) } })
    }

    /** A few MB of mixed doubles and ints, in pages of 64K. */
    val mixed: ByteArray by lazy {
        val out = java.io.ByteArrayOutputStream()
        val sources = listOf(fewDoubles, randomDoubles, roundedDoubles, ints)
        var p = 0
        while (out.size() < 3_000_000) {
            for (s in sources) out.write(s, p, 65536)
            p += 65536
        }
        out.toByteArray()
    }
}
