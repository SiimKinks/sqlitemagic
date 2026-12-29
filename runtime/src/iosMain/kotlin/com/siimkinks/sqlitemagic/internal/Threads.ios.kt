@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
@file:Suppress("NOTHING_TO_INLINE")

package com.siimkinks.sqlitemagic.internal

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.alloc
import kotlinx.cinterop.free
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import platform.posix.ETIMEDOUT
import platform.posix.nanosleep
import platform.posix.pthread_cond_broadcast
import platform.posix.pthread_cond_destroy
import platform.posix.pthread_cond_init
import platform.posix.pthread_cond_signal
import platform.posix.pthread_cond_t
import platform.posix.pthread_cond_timedwait_relative_np
import platform.posix.pthread_cond_wait
import platform.posix.pthread_mach_thread_np
import platform.posix.pthread_mutex_destroy
import platform.posix.pthread_mutex_init
import platform.posix.pthread_mutex_lock
import platform.posix.pthread_mutex_t
import platform.posix.pthread_mutex_unlock
import platform.posix.pthread_self
import platform.posix.timespec
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.createCleaner

private const val NANOS_PER_SECOND = 1_000_000_000L

internal actual class InterruptedException : Exception()

internal actual open class Thread {
  private val name = pthread_mach_thread_np(pthread_self()).toString()
  val locals = HashMap<ThreadLocal<*>, Any>()

  actual fun getName() = name

  actual open fun interrupt() = Unit
}

@kotlin.native.concurrent.ThreadLocal
private var threadOrNull: Thread? = null

internal fun thread() = threadOrNull ?: Thread().also { threadOrNull = it }

internal actual inline fun currentThread(): Thread = thread()

internal actual fun sleepNanos(nanos: Long) {
  memScoped {
    nanosleep(durationOf(nanos).ptr, null)
  }
}

internal actual open class ThreadLocal<T> actual constructor() {
  @Suppress("UNCHECKED_CAST")
  actual open fun get() = thread().locals[this] as T?

  actual open fun set(value: T?) {
    val locals = thread().locals
    when (value) {
      null -> locals.remove(this)
      else -> locals[this] = value
    }
  }
}

@OptIn(ExperimentalAtomicApi::class)
internal actual class AtomicInteger {
  private val value = AtomicInt(0)

  actual fun get() = value.load()

  actual fun incrementAndGet() = value.incrementAndFetch()

  actual fun decrementAndGet() = value.decrementAndFetch()
}

internal actual interface Condition {
  actual fun awaitUninterruptibly()

  actual fun awaitNanos(nanos: Long): Long

  actual fun signal()

  actual fun signalAll()
}

internal actual open class ReentrantLock actual constructor() {
  private val mutex = nativeHeap.alloc<pthread_mutex_t>()

  init {
    checkResult(pthread_mutex_init(mutex.ptr, null))
  }

  @Suppress("unused")
  private val cleaner = createCleaner(mutex) {
    pthread_mutex_destroy(it.ptr)
    nativeHeap.free(it)
  }

  @Volatile
  private var owner: Thread? = null
  private var holds = 0

  actual open fun isHeldByCurrentThread() = owner === thread()

  actual open fun lock() {
    if (isHeldByCurrentThread()) {
      holds++
      return
    }
    checkResult(pthread_mutex_lock(mutex.ptr))
    owner = thread()
    holds = 1
  }

  actual open fun unlock() {
    check(isHeldByCurrentThread()) { "The current thread does not hold the lock" }
    if (--holds == 0) {
      owner = null
      checkResult(pthread_mutex_unlock(mutex.ptr))
    }
  }

  actual open fun newCondition(): Condition = MutexCondition()

  private inline fun <T> releasing(wait: () -> T): T {
    check(isHeldByCurrentThread()) { "The current thread does not hold the lock" }
    val heldBefore = holds
    owner = null
    holds = 0
    try {
      return wait()
    } finally {
      owner = thread()
      holds = heldBefore
    }
  }

  private inner class MutexCondition : Condition {
    private val condition = nativeHeap.alloc<pthread_cond_t>()

    init {
      checkResult(pthread_cond_init(condition.ptr, null))
    }

    @Suppress("unused")
    private val cleaner = createCleaner(condition) {
      pthread_cond_destroy(it.ptr)
      nativeHeap.free(it)
    }

    override fun awaitUninterruptibly() = releasing {
      checkResult(pthread_cond_wait(condition.ptr, mutex.ptr))
    }

    override fun awaitNanos(nanos: Long): Long {
      val deadline = nanoTime() + nanos
      memScoped {
        val timeout = durationOf(nanos)
        val result = releasing { pthread_cond_timedwait_relative_np(condition.ptr, mutex.ptr, timeout.ptr) }
        if (result != ETIMEDOUT) {
          checkResult(result)
        }
      }
      return deadline - nanoTime()
    }

    override fun signal() = checkResult(pthread_cond_signal(condition.ptr))

    override fun signalAll() = checkResult(pthread_cond_broadcast(condition.ptr))
  }
}

private fun MemScope.durationOf(nanos: Long) = alloc<timespec>().apply {
  tv_sec = nanos / NANOS_PER_SECOND
  tv_nsec = nanos % NANOS_PER_SECOND
}

private fun checkResult(result: Int) = check(result == 0) { "Lock operation failed with error $result" }

internal val synchronizedLock = ReentrantLock()

internal actual inline fun <T> synchronized(lock: Any, block: () -> T): T = synchronizedLock.withLock(block)
