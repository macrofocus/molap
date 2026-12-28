/*
 * Copyright (c) 2026 Macrofocus GmbH
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.jdbc

import java.util.ServiceLoader
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The vendors known: those of the vendor modules on the class path (services of [JdbcVendor]), and those added with
 * [register].
 *
 * @author Luc Girardin
 */
object JdbcVendors {
    private val registered = CopyOnWriteArrayList<JdbcVendor>()

    private val loaded: List<JdbcVendor> by lazy {
        ServiceLoader.load(JdbcVendor::class.java, JdbcVendor::class.java.classLoader).toList() + OtherVendor()
    }

    /** Every vendor, those of the modules in the order of the class path, then those registered. */
    val all: List<JdbcVendor>
        get() = (loaded + registered).distinctBy { it.id }

    /** Adds a [vendor], in place of one with the same id registered before. */
    fun register(vendor: JdbcVendor) {
        registered.removeAll { it.id == vendor.id }
        registered += vendor
    }

    /** The vendor of this [id], null if there is none. */
    operator fun get(id: String): JdbcVendor? = all.firstOrNull { it.id == id }

    /** The vendor of the JDBC URL [url], by its beginning. */
    fun forUrl(url: String): JdbcVendor? = all.firstOrNull { it.accepts(url) }

    /** The vendor of the database file [name], by its extension. */
    fun forFile(name: String): JdbcVendor? {
        val lower = name.lowercase()
        return all.firstOrNull { vendor -> vendor.fileExtensions.any { lower.endsWith(".$it") } }
    }

    /** The vendor of a database by its product name ([java.sql.DatabaseMetaData.getDatabaseProductName]). */
    fun forProduct(product: String?): JdbcVendor? {
        val name = product?.lowercase()?.trim() ?: return null
        val vendors = all
        return vendors.firstOrNull { vendor -> vendor.productNames.any { it == name } }
            ?: vendors.firstOrNull { vendor -> vendor.productNames.any { it in name } }
    }

    /** The dialect of a database by its product name, [SqlDialect.Default] when no vendor knows it. */
    fun dialect(product: String?): SqlDialect = forProduct(product)?.dialect ?: SqlDialect.Default
}
