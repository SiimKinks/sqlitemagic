package com.siimkinks.sqlitemagic

import com.siimkinks.sqlitemagic.connection.PooledConnection
import com.siimkinks.sqlitemagic.internal.AtomicInteger
import com.siimkinks.sqlitemagic.internal.MutableScatterSet
import com.siimkinks.sqlitemagic.internal.ThreadLocal
import com.siimkinks.sqlitemagic.internal.sql.PreparedQuery
import kotlin.coroutines.cancellation.CancellationException

internal class RunningSnapshot(
  val dbConnection: DbConnectionImpl,
  private val pooled: PooledConnection,
  private val isDisposed: () -> Boolean,
  private val observedTables: MutableScatterSet<String>?
) {
  fun <T> run(block: () -> T): T {
    running.set(this)
    count.incrementAndGet()
    try {
      return block()
    } finally {
      count.decrementAndGet()
      running.set(null)
    }
  }

  fun checkConnection(connection: DbConnectionImpl) = check(connection === dbConnection) {
    "A snapshot query reads one connection. Run queries of another connection outside it."
  }

  private fun join(connection: DbConnectionImpl, query: PreparedQuery): PooledConnection {
    if (isDisposed()) {
      throw CancellationException("The snapshot query is no longer needed")
    }
    checkConnection(connection)
    check(!pooled.reader || !query.dependencies.readsTemporaryObjects) {
      "A snapshot query cannot read temporary tables or views outside a transaction"
    }
    if (observedTables != null) {
      check(!query.isUndeclaredRaw) {
        "Define the tables of raw SQL with observes() to read it in an observed snapshot query"
      }
      query.dependencies.observedTables.forEach(observedTables::add)
    }
    return pooled
  }

  companion object {
    private val running = ThreadLocal<RunningSnapshot?>()
    private val count = AtomicInteger()

    val current
      get() = when (count.get()) {
        0 -> null
        else -> running.get()
      }

    fun join(connection: DbConnectionImpl, query: PreparedQuery) = current?.join(
      connection = connection,
      query = query
    )

    fun checkWritable() = check(current == null) { "A snapshot query can only read" }
  }
}
