/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.graphfiles

import org.molap.graph.ExperimentalGraphApi
import org.molap.network.Network
import java.io.File

/** Reads a graph file by its extension: `.graphml`, `.gexf`, `.gml`, and `.net` or `.paj` of Pajek. */
@ExperimentalGraphApi
fun readGraphFile(file: File): GraphFile {
    val read: (ByteArray) -> GraphFile = when (file.extension.lowercase()) {
        "graphml" -> ::readGraphml
        "gexf" -> ::readGexf
        "gml" -> ::readGml
        "net", "paj" -> ::readPajek
        else -> throw IllegalArgumentException("$file is not a graph file by its extension: .graphml, .gexf, .gml, .net or .paj")
    }
    return read(file.readBytes())
}

/** Writes the network into the [file], in the format of its extension: `.graphml`, `.gexf`, `.gml` or `.net` of Pajek. */
@ExperimentalGraphApi
fun <C> Network<C>.writeGraphFile(file: File) {
    val text = when (file.extension.lowercase()) {
        "graphml" -> toGraphml()
        "gexf" -> toGexf()
        "gml" -> toGml()
        "net" -> toPajek()
        else -> throw IllegalArgumentException("$file is not a graph file by its extension: .graphml, .gexf, .gml or .net")
    }
    file.writeText(text)
}
