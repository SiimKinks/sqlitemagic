package com.siimkinks.sqlitemagic.rxjava3

import androidx.annotation.CheckResult
import com.siimkinks.sqlitemagic.Query
import com.siimkinks.sqlitemagic.internal.ClosedConnectionException
import com.siimkinks.sqlitemagic.internal.ReactiveAdapterSupport
import io.reactivex.rxjava3.core.Maybe
import io.reactivex.rxjava3.core.MaybeObserver
import io.reactivex.rxjava3.core.Scheduler
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.exceptions.Exceptions
import io.reactivex.rxjava3.plugins.RxJavaPlugins
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Creates [Maybe] that when subscribed to executes the query against a database
 * and emits query result to downstream.
 *
 * The resulting stream will be empty if query result is `null`.
 *
 * **Scheduler:** `run` does not operate by default on a particular [Scheduler].
 *
 * @return Deferred [Maybe] that when subscribed to executes the query and emits its result to downstream
 * @see [Query.runBlocking]
 */
@CheckResult
fun <T> Query<T>.run(): Maybe<T & Any> = RxJavaPlugins.onAssembly(QueryMaybe(this))

private class QueryMaybe<T>(private val query: Query<T>) : Maybe<T & Any>() {
  override fun subscribeActual(observer: MaybeObserver<in T & Any>) {
    val subscription = QueryDisposable()
    observer.onSubscribe(subscription)
    if (subscription.isDisposed) return
    try {
      val result = ReactiveAdapterSupport.run(
        query = query,
        isDisposed = subscription
      )
      if (subscription.compareAndSet(false, true)) {
        when {
          result != null -> observer.onSuccess(result)
          else -> observer.onComplete()
        }
      }
    } catch (failure: Throwable) {
      Exceptions.throwIfFatal(failure)
      when {
        subscription.compareAndSet(false, true) -> observer.onError(failure)
        failure !is ClosedConnectionException -> RxJavaPlugins.onError(failure)
      }
    }
  }

  private class QueryDisposable : AtomicBoolean(), Disposable, () -> Boolean {
    override fun dispose() = set(true)

    override fun isDisposed() = get()

    override fun invoke() = get()
  }
}
