package com.siimkinks.sqlitemagic.internal

internal expect class InterruptedException : Exception

internal expect open class Thread {
  fun getName(): String

  open fun interrupt()
}

internal expect inline fun currentThread(): Thread

internal expect fun sleepNanos(nanos: Long)

internal expect open class ThreadLocal<T>() {
  open fun get(): T?

  open fun set(value: T?)
}

internal expect class AtomicInteger() {
  fun get(): Int

  fun incrementAndGet(): Int

  fun decrementAndGet(): Int
}

internal expect interface Condition {
  fun awaitUninterruptibly()

  fun awaitNanos(nanos: Long): Long

  fun signal()

  fun signalAll()
}

internal expect open class ReentrantLock() {
  open fun lock()

  open fun unlock()

  open fun newCondition(): Condition

  open fun isHeldByCurrentThread(): Boolean
}

internal inline fun <T> ReentrantLock.withLock(block: () -> T): T {
  lock()
  try {
    return block()
  } finally {
    unlock()
  }
}

internal expect inline fun <T> synchronized(lock: Any, block: () -> T): T
