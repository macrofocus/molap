/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap

import org.junit.Assume.assumeTrue
import org.molap.compression.TestData
import java.io.File

/** The programs that some tests compare with (duckdb, zstd, lz4, brotli, a Python with pyarrow), when they are installed. */
internal object TestTools {
    private val folders = System.getenv("PATH").orEmpty().split(File.pathSeparator).filter { it.isNotEmpty() } +
        listOf("/opt/homebrew/bin", "/opt/homebrew/anaconda3/bin", "/usr/local/bin", "/usr/bin")

    /** The path of the program [name], on the PATH or in a usual folder; null when it is not installed. */
    fun find(name: String): String? = folders.map { File(it, name) }.firstOrNull { it.isFile && it.canExecute() }?.path

    /** The path of the program [name]; the test is reported as skipped when it is not installed. */
    fun require(name: String): String = required(find(name), name)

    /** A Python that imports pyarrow; the test is reported as skipped when there is none. */
    fun requirePyarrow(): String = required(TestData.pyarrowPython, "Python with pyarrow")

    private fun required(path: String?, name: String): String {
        assumeTrue("No $name", path != null)
        return path!!
    }
}
