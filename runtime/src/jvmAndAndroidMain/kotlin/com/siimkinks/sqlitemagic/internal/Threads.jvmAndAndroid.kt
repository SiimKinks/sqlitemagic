@file:Suppress("NOTHING_TO_INLINE")

package com.siimkinks.sqlitemagic.internal

import java.util.concurrent.TimeUnit.NANOSECONDS

internal actual typealias InterruptedException = java.lang.InterruptedException

internal actual typealias Thread = java.lang.Thread

internal actual inline fun currentThread(): Thread = java.lang.Thread.currentThread()

internal actual fun sleepNanos(nanos: Long) = NANOSECONDS.sleep(nanos)

internal actual typealias ThreadLocal<T> = java.lang.ThreadLocal<T>

internal actual typealias AtomicInteger = java.util.concurrent.atomic.AtomicInteger

internal actual typealias Condition = java.util.concurrent.locks.Condition

internal actual typealias ReentrantLock = java.util.concurrent.locks.ReentrantLock

internal actual inline fun <T> synchronized(lock: Any, block: () -> T): T = kotlin.synchronized(lock, block)
