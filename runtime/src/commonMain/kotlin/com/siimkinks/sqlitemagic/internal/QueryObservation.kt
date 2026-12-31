package com.siimkinks.sqlitemagic.internal

import com.siimkinks.sqlitemagic.DbConnection
import com.siimkinks.sqlitemagic.DbConnectionImpl
import com.siimkinks.sqlitemagic.NO_REGISTRATION
import com.siimkinks.sqlitemagic.Query
import com.siimkinks.sqlitemagic.SelectPlan
import com.siimkinks.sqlitemagic.internal.LogUtil.logDebug

/**
 * Change notifications of a query, for reactive adapters.
 *
 * Create it with [ReactiveAdapterSupport.observation].
 *
 * @param T Result type
 */
@InternalSqliteMagicApi
abstract class QueryObservation<T> internal constructor() {
  /** Query to run for the initial result and after every change. */
  abstract val query: Query<T>

  /**
   * Whether the query reads tables whose changes are published. A query that reads none runs only once. A snapshot
   * query finds its tables when it runs, so read this after each run.
   */
  abstract val observesChanges: Boolean

  /**
   * Resolve the connection that the query runs on: the one it was configured with, or else the current default
   * connection.
   *
   * @return Connection to pass to [register]
   */
  fun connection(): DbConnection = query.resolveConnection()

  /**
   * Deliver the changes of the tables that the query reads to [observer] until the returned registration is closed.
   *
   * If [connection] is already closed, [TableChangeObserver.onClosed] is called before this returns.
   *
   * @param connection Connection returned by [connection]
   * @param observer Receiver of the changes
   * @return Registration to close when the changes are no longer needed
   * @throws IllegalStateException if the calling thread has an active transaction on [connection]
   */
  fun register(
    connection: DbConnection,
    observer: TableChangeObserver
  ): AutoCloseable {
    val target = connection as DbConnectionImpl
    target.ensureNotInTransaction()
    return addObserver(
      connection = target,
      observer = observer
    )
  }

  internal abstract fun addObserver(connection: DbConnectionImpl, observer: TableChangeObserver): AutoCloseable
}

internal class PlanObservation<T>(
  private val plan: SelectPlan<T>
) : QueryObservation<T>() {
  override val query = plan.execution()

  override val observesChanges get() = plan.prepared.dependencies.observedTables.isNotEmpty()

  override fun addObserver(connection: DbConnectionImpl, observer: TableChangeObserver) = when {
    observesChanges -> connection.tableObservers.add(
      tables = plan.prepared.dependencies.observedTables,
      observer = LoggedObserver(
        query = plan.sql,
        observer = observer
      )
    )
    else -> NO_REGISTRATION.also {
      if (connection.isClosed) {
        observer.onClosed()
      }
    }
  }
}

internal class LoggedObserver(
  private val query: String,
  private val observer: TableChangeObserver
) : TableChangeObserver by observer {
  override fun onTablesChanged(tables: Set<String>) {
    logDebug { "NOTIFY $tables: $query" }
    observer.onTablesChanged(tables)
  }
}
