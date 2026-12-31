package com.siimkinks.sqlitemagic.coroutines

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.AUTHOR
import com.siimkinks.sqlitemagic.BOOK
import com.siimkinks.sqlitemagic.DELETE
import com.siimkinks.sqlitemagic.DbConnection
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.UPDATE
import com.siimkinks.sqlitemagic.asValue
import com.siimkinks.sqlitemagic.libraryDatabase
import com.siimkinks.sqlitemagic.query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

internal class SnapshotQueriesTest {
  @Test
  fun `an observed query emits null and follows the tables of its last run`() {
    for ((label, dispatcher) in DISPATCHERS) {
      libraryDatabase(adapterSettings = dispatcherSettings(dispatcher)).use { database ->
        val connection = database.connection
        val firstTitle = query {
          names(connection)
            .takeFirst()
            .execute()
            ?.let {
              (SELECT COLUMN BOOK.TITLE FROM BOOK ORDER_BY BOOK.ID.ASC())
                .takeFirst()
                .execute()
            }
        }.usingConnection(connection)

        val emissions = runBlocking {
          val results = firstTitle
            .observe()
            .produceIn(this)
          val initial = results.next()
          rename(
            connection = connection,
            title = "Arrakis"
          )
          val afterTitle = results.next()
          (DELETE FROM AUTHOR)
            .usingConnection(connection)
            .await()
          val withoutAuthors = results.next()
          results.cancel()
          listOf(initial, afterTitle, withoutAuthors)
        }

        assertWithMessage(label)
          .that(emissions)
          .containsExactly("Dune", "Arrakis", null)
          .inOrder()
      }
    }
  }

  @Test
  fun `every collector follows the tables of its own runs`() {
    libraryDatabase(adapterSettings = dispatcherSettings(Dispatchers.IO)).use { database ->
      val connection = database.connection
      val readers = AtomicInteger()
      val query = query {
        when (readers.getAndIncrement()) {
          0 -> names(connection).execute()
          else -> titles(connection).execute()
        }
      }
        .usingConnection(connection)
        .observe()

      val received = runBlocking {
        val first = query.produceIn(this)
        val firstInitial = first.next()
        val second = query.produceIn(this)
        val secondInitial = second.next()
        rename(
          connection = connection,
          title = "Arrakis"
        )
        val secondAfter = second.next()
        val firstAfter = first
          .tryReceive()
          .getOrNull()
        first.cancel()
        second.cancel()
        listOf(firstInitial, secondInitial, secondAfter, firstAfter)
      }

      assertThat(received).isEqualTo(
        listOf(
          listOf("Ada", "Grace", "Linus"),
          listOf("Dune", "Emma", "Kernel"),
          listOf("Arrakis", "Arrakis", "Arrakis"),
          null
        )
      )
    }
  }

  @Test
  fun `observing completes when nothing can change it or the connection closes and fails with the query`() {
    for ((label, dispatcher) in DISPATCHERS) {
      libraryDatabase(adapterSettings = dispatcherSettings(dispatcher)).use { database ->
        val connection = database.connection
        val withoutTables = query {
          SELECT
            .COLUMN(8L.asValue())
            .takeFirst()
            .execute()
        }.usingConnection(connection)
        val failures = listOf(IllegalStateException("no result"), CancellationException("cancelled read"))

        val outcome = runBlocking {
          withTimeout(10.seconds) {
            Triple(
              first = withoutTables
                .observe()
                .toList(),
              second = failures.map { failure ->
                runCatching {
                  query<Unit> { throw failure }
                    .usingConnection(connection)
                    .observe()
                    .toList()
                }
                .exceptionOrNull()
                ?.message
              },
              third = query { names(connection).execute().size }
                .usingConnection(connection)
                .observe()
                .onEach { connection.close() }
                .toList()
            )
          }
        }

        assertWithMessage(label)
          .that(outcome)
          .isEqualTo(
            Triple(
              first = listOf(8L),
              second = listOf("no result", "cancelled read"),
              third = listOf(3)
            )
          )
      }
    }
  }

  @Test
  fun `awaiting joins the coroutine transaction and fails inside a blocking one`() {
    libraryDatabase(adapterSettings = dispatcherSettings(Dispatchers.IO)).use { database ->
      val connection = database.connection
      val names = query { names(connection).execute() }.usingConnection(connection)

      val inTransaction = runBlocking {
        connection.withTransaction {
          (DELETE FROM AUTHOR WHERE (AUTHOR.ID IS 1L))
            .usingConnection(connection)
            .await()
          names.await()
        }
      }
      val failure = connection
        .newTransaction()
        .use { assertThrows(IllegalStateException::class.java) { runBlocking { names.await() } } }

      assertThat(inTransaction to failure.message)
        .isEqualTo(listOf("Grace", "Linus") to "Cannot execute observable query in a transaction.")
    }
  }

  @Test
  fun `cancelling a collection stops its run before the next query`() {
    libraryDatabase(adapterSettings = dispatcherSettings(Dispatchers.IO)).use { database ->
      val connection = database.connection
      val entered = CountDownLatch(1)
      val release = CountDownLatch(1)
      val completedRuns = AtomicInteger()
      val query = query {
        entered.countDown()
        release.await()
        names(connection).execute()
        completedRuns.incrementAndGet()
      }.usingConnection(connection)

      runBlocking {
        val collection = launch(start = UNDISPATCHED) {
          query
            .observe()
            .collect {}
        }
        launch(Dispatchers.IO) {
          check(entered.await(5, SECONDS))
          collection.cancel()
          release.countDown()
        }.join()
        collection.cancelAndJoin()
      }

      assertThat(completedRuns.get() to names(connection).execute().size).isEqualTo(0 to 3)
    }
  }

  private fun names(connection: DbConnection) = (SELECT COLUMN AUTHOR.NAME FROM AUTHOR ORDER_BY AUTHOR.ID.ASC())
    .usingConnection(connection)

  private fun titles(connection: DbConnection) = (SELECT COLUMN BOOK.TITLE FROM BOOK ORDER_BY BOOK.ID.ASC())
    .usingConnection(connection)

  private suspend fun rename(connection: DbConnection, title: String) = (UPDATE TABLE BOOK SET (BOOK.TITLE to title))
    .usingConnection(connection)
    .await()

  private suspend fun <T> ReceiveChannel<T>.next() = withTimeout(10.seconds) { receive() }

  private companion object {
    val DISPATCHERS = mapOf<String, CoroutineDispatcher>(
      "in the collector's context" to Dispatchers.Unconfined,
      "on the query dispatcher" to Dispatchers.IO
    )
  }
}
