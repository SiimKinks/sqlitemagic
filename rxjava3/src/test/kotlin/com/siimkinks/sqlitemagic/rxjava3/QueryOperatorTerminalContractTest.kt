package com.siimkinks.sqlitemagic.rxjava3

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.DbConnectionImpl
import com.siimkinks.sqlitemagic.Query
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Observer
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.plugins.RxJavaPlugins
import io.reactivex.rxjava3.subjects.PublishSubject
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions

internal class QueryOperatorTerminalContractTest {
  @Test
  fun `natural completion and error forward before upstream finally like map`() {
    for (complete in listOf(true, false)) {
      val events = mutableListOf<String>()
      val source = PublishSubject.create<Query<Any>>()
      val observer = source
        .doFinally { events.add("upstream finally") }
        .lift(runEach())
        .record(events)
      val failure = IllegalArgumentException("upstream failed")
      when {
        complete -> {
          source.onComplete()
          observer.assertResult()
        }
        else -> {
          source.onError(failure)
          observer
            .assertNoValues()
            .assertError(failure)
            .assertNotComplete()
        }
      }
      assertThat(events)
        .containsExactly(
          when {
            complete -> "downstream complete"
            else -> "downstream error"
          },
          "upstream finally"
        )
        .inOrder()
    }
  }

  @Test
  fun `mapping failure disposes upstream before error like map`() {
    val failure = IllegalArgumentException("mapping failed")
    val query = object : Query<Any>(mock()) {
      override fun run(dbConnection: DbConnectionImpl, isDisposed: () -> Boolean): Any = throw failure
    }
    val events = mutableListOf<String>()
    val source = PublishSubject.create<Query<Any>>()
    val observer = source
      .doFinally { events.add("upstream finally") }
      .lift(runEach())
      .record(events)
    source.onNext(query)
    observer
      .assertNoValues()
      .assertError(failure)
      .assertNotComplete()
    assertThat(source.hasObservers()).isFalse()
    source.onNext(query)
    source.onComplete()
    observer
      .assertNoValues()
      .assertError(failure)
      .assertNotComplete()
    assertThat(events)
      .containsExactly("upstream finally", "downstream error")
      .inOrder()
  }

  @Test
  fun `lifted operator ignores duplicate signals and reports late errors`() {
    val pluginErrors = mutableListOf<Throwable>()
    RxJavaPlugins.setErrorHandler(pluginErrors::add)
    try {
      for (complete in listOf(true, false)) {
        val source = ManualSource()
        val ignoredQuery = mock<Query<Any>>()
        val observer = source.lift(runEach())
          .doOnComplete { source.observer.onNext(ignoredQuery) }
          .doOnError { source.observer.onNext(ignoredQuery) }
          .test()
        val failure = IllegalArgumentException("initial failure")
        when {
          complete -> source.observer.onComplete()
          else -> source.observer.onError(failure)
        }
        source.observer.onNext(ignoredQuery)
        source.observer.onComplete()
        val lateFailure = IllegalArgumentException("late failure")
        source.observer.onError(lateFailure)
        when {
          complete -> observer.assertResult()
          else -> observer
            .assertNoValues()
            .assertError(failure)
            .assertNotComplete()
        }
        verifyNoInteractions(ignoredQuery)
        assertThat(source.upstream.isDisposed).isFalse()
        assertThat(pluginErrors.last()).isSameInstanceAs(lateFailure)
      }
      assertThat(pluginErrors).hasSize(2)
    } finally {
      RxJavaPlugins.reset()
    }
  }

  @Test
  fun `explicit cancellation detaches upstream and suppresses signals`() {
    val source = PublishSubject.create<Query<Any>>()
    val events = mutableListOf<String>()
    val observer = source
      .doFinally { events.add("upstream finally") }
      .lift(runEach())
      .record(events)
    assertThat(source.hasObservers()).isTrue()
    observer.dispose()
    observer.dispose()
    assertThat(source.hasObservers()).isFalse()
    val ignoredQuery = mock<Query<Any>>()
    source.onNext(ignoredQuery)
    source.onComplete()
    observer.assertEmpty()
    verifyNoInteractions(ignoredQuery)
    assertThat(events).containsExactly("upstream finally")
  }

  private fun Observable<*>.record(events: MutableList<String>) =
    doOnComplete { events.add("downstream complete") }
      .doOnError { events.add("downstream error") }
      .test()

  private class ManualSource : Observable<Query<Any>>() {
    lateinit var observer: Observer<in Query<Any>>
    val upstream = Disposable.empty()

    override fun subscribeActual(observer: Observer<in Query<Any>>) {
      this.observer = observer
      observer.onSubscribe(upstream)
    }
  }
}
