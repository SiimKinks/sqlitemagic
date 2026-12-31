package com.siimkinks.sqlitemagic.coroutines

import androidx.annotation.CheckResult
import com.siimkinks.sqlitemagic.SnapshotQuery
import com.siimkinks.sqlitemagic.internal.ReactiveAdapterSupport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * Create a cold [Flow] of the results of this query.
 *
 * A collector receives the initial result and a new one whenever the data of a table that the last run read changes
 * through the SqliteMagic provided operations. The tables are found while the query runs, so they can differ from run
 * to run. Collecting starts listening for changes before the first run and stops when the collection ends.
 *
 * Changes made while the query runs or its result is being processed are combined into one further run.
 *
 * The query runs on the [CoroutineDispatcher] supplied to [dispatchCoroutineQueriesOn]. The next run can start while
 * the collector still processes the previous result. Cancellation stops a run before its next query.
 *
 * The flow completes when the connection is closed, or after the first result if the query reads no tables whose
 * changes are published. It fails when the query fails. Collecting fails with [IllegalStateException] on a thread that
 * has an active transaction.
 */
@CheckResult
fun <T> SnapshotQuery<T>.observe(): Flow<T> = flow {
  emitAll(
    QueryResults(
      observation = ReactiveAdapterSupport.observation(this@observe),
      transform = ::identity,
      emitsNull = true
    )
  )
}

/**
 * Execute this query against a database and return its result.
 *
 * The query runs on the [CoroutineDispatcher] supplied to [dispatchCoroutineQueriesOn]. Cancellation stops it before
 * its next query. Inside [withTransaction] of its connection, it runs in the transaction and reads its changes.
 *
 * @return Query result
 * @throws IllegalStateException if called on a thread that has an active transaction outside [withTransaction] of its
 *     connection
 */
suspend fun <T> SnapshotQuery<T>.await(): T = ReactiveAdapterSupport
  .execution(this)
  .run()
