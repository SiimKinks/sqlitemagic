package com.siimkinks.sqlitemagic.rxjava3

import com.siimkinks.sqlitemagic.Query
import com.siimkinks.sqlitemagic.internal.ClosedConnectionException
import com.siimkinks.sqlitemagic.internal.ReactiveAdapterSupport
import io.reactivex.rxjava3.core.ObservableOperator
import io.reactivex.rxjava3.core.Observer
import io.reactivex.rxjava3.exceptions.Exceptions
import io.reactivex.rxjava3.observers.DisposableObserver
import io.reactivex.rxjava3.plugins.RxJavaPlugins
import java.util.concurrent.CancellationException

internal fun <T> runEach() = runEach<T, T & Any> { it }

internal fun <T, R : Any> runEach(transform: (T) -> R?) = ObservableOperator<R, Query<T>> { downstream ->
  MappingObserver(
    downstream = downstream,
    transform = transform
  )
}

private class MappingObserver<T, R : Any>(
  private val downstream: Observer<in R>,
  private val transform: (T) -> R?
) : DisposableObserver<Query<T>>() {
  private var done = false
  private val checkDisposed: () -> Boolean = ::isDisposed

  override fun onStart() = downstream.onSubscribe(this)

  override fun onNext(query: Query<T>) {
    if (done || isDisposed) return
    try {
      val result = transform(
        ReactiveAdapterSupport.run(
          query = query,
          isDisposed = checkDisposed
        )
      )
      if (result != null && !isDisposed) {
        downstream.onNext(result)
      }
    } catch (error: Throwable) {
      Exceptions.throwIfFatal(error)
      when {
        error is ClosedConnectionException -> Unit
        done || isDisposed -> if (error !is CancellationException) RxJavaPlugins.onError(error)
        else -> {
          done = true
          dispose()
          downstream.onError(error)
        }
      }
    }
  }

  override fun onComplete() {
    if (!done && !isDisposed) {
      done = true
      downstream.onComplete()
    }
  }

  override fun onError(error: Throwable) = when {
    done || isDisposed -> RxJavaPlugins.onError(error)
    else -> {
      done = true
      downstream.onError(error)
    }
  }
}
