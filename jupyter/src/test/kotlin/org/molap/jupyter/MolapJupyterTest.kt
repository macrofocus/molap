/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jupyter

import org.jetbrains.kotlinx.jupyter.api.MimeTypedResult
import org.jetbrains.kotlinx.jupyter.testkit.JupyterReplTestCase
import kotlin.test.Test
import kotlin.test.assertTrue

/** A cell of a notebook (the kernel of the test kit, MOLAP loaded by its integration) showing a data frame. */
class MolapJupyterTest : JupyterReplTestCase() {
    @Test
    fun rendersDataFramesAsTables() {
        val result = execRendered("""dataFrameOf("name", "price")("a", 1.5, "b", 2.0).groupBy("name").sum("price")""")
        val html = (result as MimeTypedResult)["text/html"]!!
        assertTrue("<table" in html && "price" in html && "1.5" in html, html)
    }
}
