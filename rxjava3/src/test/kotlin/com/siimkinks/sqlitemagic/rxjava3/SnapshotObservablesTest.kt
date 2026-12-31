package com.siimkinks.sqlitemagic.rxjava3

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.AUTHOR
import com.siimkinks.sqlitemagic.BOOK
import com.siimkinks.sqlitemagic.DELETE
import com.siimkinks.sqlitemagic.DbConnection
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.UPDATE
import com.siimkinks.sqlitemagic.asValue
import com.siimkinks.sqlitemagic.libraryDatabase
import com.siimkinks.sqlitemagic.query
import io.reactivex.rxjava3.plugins.RxJavaPlugins
import io.reactivex.rxjava3.schedulers.Schedulers
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS

internal class SnapshotObservablesTest {
  @Test
  fun `an observed query follows the tables of its last run`() {
    libraryDatabase(adapterSettings = querySchedulerSettings()).use { database ->
      val connection = database.connection
      val observer = query {
        val names = names(connection).execute()
        when {
          names.size == 3 -> names
          else -> titles(connection).execute()
        }
      }
        .usingConnection(connection)
        .observe()
        .test()
      val rename = (UPDATE TABLE BOOK SET (BOOK.TITLE to "Arrakis")).usingConnection(connection)

      rename.execute()
      (DELETE FROM AUTHOR)
        .usingConnection(connection)
        .execute()
      rename.execute()
      connection.close()

      val titles = List(3) { "Arrakis" }
      observer.assertResult(listOf("Ada", "Grace", "Linus"), titles, titles)
    }
  }

  @Test
  fun `a query without tables completes and a failing one fails without keeping an observer`() {
    libraryDatabase(adapterSettings = querySchedulerSettings()).use { database ->
      val connection = database.connection
      val failure = IllegalStateException("no result")
      var runs = 0

      query {
        runs++
        SELECT
          .COLUMN(8L.asValue())
          .execute()
      }
        .usingConnection(connection)
        .observe()
        .test()
        .assertResult(listOf(8L))
      query<List<String>> {
        runs++
        names(connection).execute()
        throw failure
      }
        .usingConnection(connection)
        .observe()
        .test()
        .assertFailure(IllegalStateException::class.java)
      (DELETE FROM AUTHOR)
        .usingConnection(connection)
        .execute()

      assertThat(runs).isEqualTo(2)
    }
  }

  @Test
  fun `disposing stops a run before its next query without an undeliverable error`() {
    val undeliverable = CopyOnWriteArrayList<Throwable>()
    val executor = Executors.newSingleThreadExecutor()
    RxJavaPlugins.setErrorHandler(undeliverable::add)
    try {
      libraryDatabase(adapterSettings = querySchedulerSettings(Schedulers.from(executor))).use { database ->
        val connection = database.connection
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var ranQuery = false
        val subscription = query {
          entered.countDown()
          release.await()
          names(connection).execute()
          ranQuery = true
        }
          .usingConnection(connection)
          .observe()
          .subscribe()
        check(entered.await(5, SECONDS))

        subscription.dispose()
        release.countDown()
        executor
          .submit {}
          .get(5, SECONDS)

        assertThat(ranQuery to undeliverable).isEqualTo(false to emptyList<Throwable>())
      }
    } finally {
      RxJavaPlugins.reset()
      executor.shutdownNow()
    }
  }

  private fun names(connection: DbConnection) = (SELECT COLUMN AUTHOR.NAME FROM AUTHOR ORDER_BY AUTHOR.ID.ASC())
    .usingConnection(connection)

  private fun titles(connection: DbConnection) = (SELECT COLUMN BOOK.TITLE FROM BOOK).usingConnection(connection)
}
