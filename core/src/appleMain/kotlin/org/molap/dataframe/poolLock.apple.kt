/*
 * Copyright (c) 2026 Macrofocus GmbH
 * Author: Luc Girardin <luc.girardin@macrofocus.com>
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(ExperimentalForeignApi::class)

package org.molap.dataframe

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import platform.posix.pthread_cond_broadcast
import platform.posix.pthread_cond_init
import platform.posix.pthread_cond_signal
import platform.posix.pthread_cond_t
import platform.posix.pthread_cond_wait
import platform.posix.pthread_mutex_init
import platform.posix.pthread_mutex_lock
import platform.posix.pthread_mutex_t
import platform.posix.pthread_mutex_unlock

// The mutex and the condition of the pool of mapInParallel on Apple's systems, where pthreads' types are structs (the same file in
// appleMain and linuxMain; mingwMain has those of winpthreads)

internal actual class PoolLock actual constructor() {
    internal val mutex = nativeHeap.alloc<pthread_mutex_t>().also { pthread_mutex_init(it.ptr, null) }
    actual fun lock() { pthread_mutex_lock(mutex.ptr) }
    actual fun unlock() { pthread_mutex_unlock(mutex.ptr) }
}

internal actual class PoolCondition actual constructor() {
    private val condition = nativeHeap.alloc<pthread_cond_t>().also { pthread_cond_init(it.ptr, null) }
    actual fun await(lock: PoolLock) { pthread_cond_wait(condition.ptr, lock.mutex.ptr) }
    actual fun signal() { pthread_cond_signal(condition.ptr) }
    actual fun broadcast() { pthread_cond_broadcast(condition.ptr) }
}
