package com.siimkinks.sqlitemagic

import androidx.annotation.CheckResult
import com.siimkinks.sqlitemagic.internal.LoggedObserver
import com.siimkinks.sqlitemagic.internal.MutableScatterSet
import com.siimkinks.sqlitemagic.internal.QueryObservation
import com.siimkinks.sqlitemagic.internal.ReentrantLock
import com.siimkinks.sqlitemagic.internal.TableChangeObserver
import com.siimkinks.sqlitemagic.internal.withLock

/**
 * Create a query that computes its result from several queries, which all read the same state of the database.
 *
 * Use it when Kotlin decides between the queries, or to combine compiled and raw queries. A fixed set of results can
 * also be selected in one query, with [asList] and [asScalar].
 *
 * [block] runs its queries with `execute()`. It runs every time the returned query is executed, and again after every
 * change when it is observed, so it should only read and build its result. It holds a database connection until it
 * returns, so keep it short.
 *
 * Queries that [block] runs on other threads, also through `runBlocking`, read their own state and are not observed.
 * Do not wait for them in [block]: on a connection without readers they cannot run until it returns.
 *
 * These fail with [IllegalStateException]:
 * - writes and new transactions
 * - queries of another [DbConnection]
 * - queries of temporary tables and views, unless the query runs in a transaction or the connection has no readers
 * - when observed, raw SELECT statements that do not define their tables with `observes`
 *
 * Example:
 * ```
 * val tasks = query {
 *   val account = Account.CURRENT.execute()
 *   when {
 *     account == null -> Tasks.SignedOut
 *     account.usesWorkspace -> Tasks.Shared(WorkspaceTask.of(account.workspaceId).execute())
 *     else -> Tasks.Local(Draft.ALL.execute())
 *   }
 * }
 * ```
 *
 * @param block Reads the database and builds the result
 * @return Query that runs [block]
 */
@CheckResult
fun <T> query(block: () -> T) = SnapshotQuery(
  connection = null,
  block = block
)

/**
 * Query that computes its result from several queries, which all read the same state of the database.
 *
 * Create it with [query]. This object is immutable and can be shared across multiple threads without side
 * effects.
 *
 * @param T Result type
 */
class SnapshotQuery<T> internal constructor(
  private val connection: DbConnectionImpl?,
  private val block: () -> T
) {
  /**
   * Configure this query to use provided connection for database operation.
   *
   * Queries inside the snapshot query that name no connection use it too.
   *
   * @param connection Database connection
   * @return Snapshot query
   */
  @CheckResult
  fun usingConnection(connection: DbConnection) = SnapshotQuery(
    connection = connection as DbConnectionImpl,
    block = block
  )

  /**
   * Execute this query against a database.
   *
   * Inside a transaction, it reads the changes of the transaction. Inside another snapshot query, it reads the state
   * of that query. This method runs synchronously in the calling thread.
   *
   * @return Query result
   */
  fun execute(): T = run(
    dbConnection = connection.orDefault(),
    isDisposed = NOT_DISPOSED,
    observedTables = null
  )

  internal fun execution(): Query<T> = SnapshotExecution(
    connection = connection,
    query = this
  )

  internal fun observation(): QueryObservation<T> = SnapshotObservation(
    connection = connection,
    snapshot = this
  )

  internal fun run(
    dbConnection: DbConnectionImpl,
    isDisposed: () -> Boolean,
    observedTables: MutableScatterSet<String>?
  ): T {
    val outer = RunningSnapshot.current
    if (outer != null) {
      outer.checkConnection(dbConnection)
      return block()
    }
    return dbConnection.read(
      requiresWriter = false,
      rows = true
    ) { pooled ->
      pooled.inSnapshot(includesWriter = true) {
        RunningSnapshot(
          dbConnection = dbConnection,
          pooled = pooled,
          isDisposed = isDisposed,
          observedTables = observedTables
        ).run(block)
      }
    }
  }
}

private class SnapshotExecution<T>(
  connection: DbConnectionImpl?,
  private val query: SnapshotQuery<T>
) : Query<T>(connection) {
  override fun run(dbConnection: DbConnectionImpl, isDisposed: () -> Boolean) = query.run(
    dbConnection = dbConnection,
    isDisposed = isDisposed,
    observedTables = null
  )
}

private class SnapshotObservation<T>(
  connection: DbConnectionImpl?,
  snapshot: SnapshotQuery<T>
) : QueryObservation<T>() {
  private val lock = ReentrantLock()
  private var observedTables = MutableScatterSet<String>(initialCapacity = 0)
  private var changedDuringRun: MutableScatterSet<String>? = null
  private var observer: TableChangeObserver? = null

  override val query = object : Query<T>(connection) {
    override fun run(dbConnection: DbConnectionImpl, isDisposed: () -> Boolean): T {
      val tables = MutableScatterSet<String>()
      lock.withLock { changedDuringRun = MutableScatterSet(initialCapacity = 0) }
      val result = snapshot.run(
        dbConnection = dbConnection,
        isDisposed = isDisposed,
        observedTables = tables
      )
      finishRun(tables)
      return result
    }
  }

  override val observesChanges get() = observedTables.isNotEmpty()

  override fun addObserver(connection: DbConnectionImpl, observer: TableChangeObserver): AutoCloseable {
    val logged = LoggedObserver(
      query = "query { }",
      observer = observer
    )
    this.observer = logged
    return connection.tableObservers.add(
      tables = null,
      observer = object : TableChangeObserver by logged {
        override fun onTablesChanged(tables: Set<String>) {
          if (affectsLastRun(tables)) {
            logged.onTablesChanged(tables)
          }
        }
      }
    )
  }

  private fun finishRun(tables: MutableScatterSet<String>) {
    val changed = lock.withLock {
      observedTables = tables
      changedDuringRun.also { changedDuringRun = null }
    }
    if (changed != null && tables.any(changed::contains)) {
      observer?.onTablesChanged(changed.asSet())
    }
  }

  private fun affectsLastRun(tables: Set<String>) = lock.withLock {
    when (val changed = changedDuringRun) {
      null -> observedTables.any(tables::contains)
      else -> {
        tables.forEach(changed::add)
        false
      }
    }
  }
}
