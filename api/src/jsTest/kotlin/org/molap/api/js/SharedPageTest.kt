/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
package org.molap.api.js

import org.molap.api.Frame
import kotlin.js.Promise
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * MOLAP in a page with another library made with Kotlin/JS: the dispatcher of kotlinx.coroutines, which each keeps in
 * `window.coroutineDispatcher`, is neither read nor written.
 */
class SharedPageTest {
    @Test
    fun readParquetLeavesTheDispatcherOfThePage(): Promise<Unit> {
        val bytes = Frame.readCsv("city,units\nZurich,3\nBern,4").toParquet()
        val touched = js("[]")
        val before = js("globalThis.window")
        // what kotlinx.coroutines takes for a browser
        js("globalThis.window = Object.defineProperty({ addEventListener: function() {} }, 'coroutineDispatcher', { get: function() { touched.push('read'); return {}; }, set: function() { touched.push('written'); } })")
        return readParquet(bytes).then(
            { frame ->
                js("globalThis.window = before")
                assertEquals(2, frame.height)
                assertEquals(0, touched.length.unsafeCast<Int>())
            },
            { error ->
                js("globalThis.window = before")
                throw error
            },
        )
    }

    @Test
    fun readParquetRejectsWhatIsNot(): Promise<Unit> =
        readParquet(byteArrayOf(1, 2, 3)).then({ throw AssertionError("read") }, { })
}
