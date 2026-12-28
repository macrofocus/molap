/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalGraphApi::class)

package org.molap.graphfiles

import org.molap.dataframe.columnStoreOf
import org.molap.dataframe.dataColumnOf
import org.molap.graph.ExperimentalGraphApi
import org.molap.network.networkOfLinks
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ReadGraphFileTest {
    @Test
    fun byTheExtension() {
        val network = networkOfLinks(columnStoreOf("from" to dataColumnOf("Zürich", "Bern"), "to" to dataColumnOf("Bern", "Genève")), "from", "to", key = "city")
        for (extension in listOf("graphml", "GEXF", "gml", "net")) {
            val file = File.createTempFile("network", ".$extension")
            try {
                network.writeGraphFile(file)
                val read = readGraphFile(file)
                assertEquals(listOf<Any?>("Zürich", "Bern", "Genève"), read.nodes.rows().map { read.nodes.getValueAt(it, if (extension == "graphml") "Id" else "Label") }, extension)
                assertEquals(2, read.network().graph.linkCount)
            } finally {
                file.delete()
            }
        }
        assertFailsWith<IllegalArgumentException> { readGraphFile(File("network.csv")) }
        assertFailsWith<IllegalArgumentException> { network.writeGraphFile(File("network.csv")) }
    }
}
