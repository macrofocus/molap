/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.examples

import org.molap.dataframe.toHtml
import kotlin.test.Test
import kotlin.test.assertTrue

class Notebooks {
    private val sales = Data.sales()

    @Test
    fun html() {
        // tag::to-html[]
        // what a notebook shows for a frame: an HTML table of its first rows, the classes of its columns
        val html = sales.toHtml(maxRows = 5)
        // end::to-html[]
        assertTrue("<table" in html && "Zurich" in html && "5 of 12 rows" in html, html)
    }
}
