package com.siimkinks.sqlitemagic.internal

import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode.SAFE
import kotlin.native.concurrent.Worker
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(ObsoleteWorkersApi::class)
internal class ThreadsTest {
  private val workers = List(8) { Worker.start() }

  @AfterTest
  fun close() = workers.forEach { it.requestTermination().result }

  private fun <T> Worker.run(block: () -> T) = execute(
    mode = SAFE,
    producer = { block }
  ) { it() }

  @Test
  fun `a held lock excludes other threads until its last unlock`() {
    val lock = ReentrantLock()
    var count = 0

    workers
      .map { worker ->
        worker.run {
          repeat(5_000) {
            lock.withLock { lock.withLock { count++ } }
          }
        }
      }
      .forEach { it.result }

    assertEquals(
      expected = 40_000,
      actual = count
    )
    assertFailsWith<IllegalStateException> { lock.unlock() }
  }

  @Test
  fun `a waiting thread releases every hold and takes them back`() {
    val lock = ReentrantLock()
    val changed = lock.newCondition()
    var isWaiting = false
    var isReady = false
    val waiter = workers.first().run {
      lock.withLock {
        lock.withLock {
          isWaiting = true
          while (!isReady) {
            changed.awaitUninterruptibly()
          }
        }
        lock.isHeldByCurrentThread()
      }
    }
    while (!lock.withLock { isWaiting }) {
      sleepNanos(1_000)
    }
    lock.withLock {
      isReady = true
      changed.signal()
    }

    assertTrue(waiter.result)
  }

  @Test
  fun `a timed wait ends at its deadline`() {
    val lock = ReentrantLock()
    val start = nanoTime()

    val remaining = lock.withLock { lock.newCondition().awaitNanos(20_000_000) }

    assertTrue(remaining <= 0)
    assertTrue(nanoTime() - start >= 20_000_000)
  }

  @Test
  fun `thread locals and the current thread differ between threads`() {
    val local = ThreadLocal<String>()
    local.set("main")

    val (seen, thread) = workers.first().run {
      val before = local.get()
      local.set("worker")
      listOf(before, local.get()) to currentThread()
    }.result
    local.set(null)

    assertEquals(
      expected = listOf(null, "worker"),
      actual = seen
    )
    assertTrue(thread !== currentThread())
    assertEquals(
      expected = null,
      actual = local.get()
    )
  }
}
