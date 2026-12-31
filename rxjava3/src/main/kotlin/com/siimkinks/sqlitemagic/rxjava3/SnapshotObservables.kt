package com.siimkinks.sqlitemagic.rxjava3

import androidx.annotation.CheckResult
import com.siimkinks.sqlitemagic.SnapshotQuery
import com.siimkinks.sqlitemagic.internal.ReactiveAdapterSupport
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Scheduler

/**
 * Create an [Observable] of the results of this query.
 *
 * Subscribers receive the initial result and a new one whenever the data of a table that the last run read changes
 * through the SqliteMagic provided operations. The tables are found while the query runs, so they can differ from run
 * to run. Unsubscribe when you no longer want updates to a query, which also stops a run before its next query.
 *
 * Changes made while the query runs or its result is being processed are combined into one further run.
 *
 * The query runs and its results are emitted on the [Scheduler] supplied to [scheduleRxQueriesOn], so calling
 * [Observable.subscribeOn] on the returned observable has no effect. Use [Observable.firstOrError] to run it once.
 *
 * The observable completes when the connection is closed, or after the first result if the query reads no tables whose
 * changes are published. It fails when the query fails.
 */
@CheckResult
fun <T : Any> SnapshotQuery<T>.observe(): Observable<T> = Observable.defer {
  QueryNotifications(ReactiveAdapterSupport.observation(this)).lift(runEach())
}
