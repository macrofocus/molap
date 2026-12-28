/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package org.molap.api.c

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.asStableRef
import org.molap.api.SqlContext
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.CName

// SQL in the C library (molap.h, "SQL"): molap_sql over one frame (the table "self"), and contexts of frames registered
// under names (a StableRef of a SqlContext, released with molap_context_free). Errors as for the other functions.

private fun contextOf(handle: COpaquePointer?): SqlContext =
    handle?.asStableRef<SqlContext>()?.get() ?: throw IllegalArgumentException("NULL context")

/** The result of the SQL [query] over the frame, the table `self`; null on an error ([lastError]). */
@CName("molap_sql")
fun sql(f: COpaquePointer?, query: CPointer<ByteVar>?): COpaquePointer? = frame { frameOf(f).sql(string(query, "query")) }

/** A context, in which SQL queries read the frames registered as tables. */
@CName("molap_context_new")
fun contextNew(): COpaquePointer = StableRef.create(SqlContext()).asCPointer()

/** Frees a context. */
@CName("molap_context_free")
fun contextFree(context: COpaquePointer?) {
    context?.asStableRef<SqlContext>()?.dispose()
}

/** Registers the [frame] as the table [name]. Returns 0, or -1 on an error ([lastError]). */
@CName("molap_context_register")
fun contextRegister(context: COpaquePointer?, name: CPointer<ByteVar>?, frame: COpaquePointer?): Int = status {
    contextOf(context).register(string(name, "name"), frameOf(frame))
}

/** Removes the table [name]. Returns 1, 0 if there was none, or -1 on an error ([lastError]). */
@CName("molap_context_unregister")
fun contextUnregister(context: COpaquePointer?, name: CPointer<ByteVar>?): Int = try {
    if (contextOf(context).unregister(string(name, "name"))) 1 else 0
} catch (t: Throwable) {
    setError(t)
    -1
}

/** The names of the tables, a line each, a string to free with [releaseString]; null on an error ([lastError]). */
@CName("molap_context_tables")
fun contextTables(context: COpaquePointer?): CPointer<ByteVar>? = try {
    cString(contextOf(context).tables().joinToString("\n"))
} catch (t: Throwable) {
    setError(t)
    null
}

/** The result of the SQL [query] over the tables of the context, null on an error ([lastError]). */
@CName("molap_context_execute")
fun contextExecute(context: COpaquePointer?, query: CPointer<ByteVar>?): COpaquePointer? =
    frame { contextOf(context).execute(string(query, "query")) }
