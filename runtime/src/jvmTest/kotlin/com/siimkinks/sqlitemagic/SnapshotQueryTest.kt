package com.siimkinks.sqlitemagic

import androidx.sqlite.SQLiteConnection
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.SqlType.LONG
import com.siimkinks.sqlitemagic.SqlType.STRING
import com.siimkinks.sqlitemagic.connection.ConnectionOptions
import com.siimkinks.sqlitemagic.connection.databasePath
import com.siimkinks.sqlitemagic.internal.ReactiveAdapterSupport
import com.siimkinks.sqlitemagic.internal.WriterWait
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.coroutines.cancellation.CancellationException

internal class SnapshotQueryTest {
  @get:Rule
  val folder = TemporaryFolder()

  @Test
  fun `every query of a run reads one state of the database`() {
    val readers = mapOf(
      "reader connections" to 4,
      "one connection" to 0
    )
    for ((label, readerConnections) in readers) {
      val path = folder.databasePath("$label.db")
      library(
        path = path,
        readerConnections = readerConnections
      ).use { connection ->
        library(path = path).use { other ->
          val names = names(connection)
          val total = (SELECT FROM AUTHOR)
            .usingConnection(connection)
            .count()
          val raw = (SELECT RAW "SELECT count(*) FROM author")
            .readAs(LONG)
            .usingConnection(connection)
            .takeFirst()
          val listed = SELECT
            .COLUMNS(
              (SELECT COLUMN AUTHOR.NAME FROM AUTHOR ORDER_BY AUTHOR.ID.ASC()).asList(),
              (SELECT COLUMN COUNT() FROM AUTHOR).asScalar()
            )
            .usingConnection(connection)
            .takeFirst()
          val read = { listOf(names.execute(), total.execute(), raw.execute(), listed.execute()) }
          names(other).execute()
          val before = read()

          val (first, second) = query {
            val first = read()
            onOtherThread {
              delete(
                connection = other,
                id = 1
              )
            }
            first to read()
          }
            .usingConnection(connection)
            .execute()

          assertWithMessage(label)
            .that(listOf(first, second, read()))
            .isEqualTo(
              listOf(before, before, listOf(listOf("Grace"), 1L, 1L, Row2(listOf("Grace"), 1L)))
            )
        }
      }
    }
  }

  @Test
  fun `a coroutine call that opens the database or waited for it leaves the writer free while the block runs`() {
    library().use { connection ->
      assertWithMessage("opens the database")
        .that(namesAroundDelete(connection = connection))
        .isEqualTo((listOf("Ada", "Grace") to listOf("Ada", "Grace")) to listOf("Grace"))
    }

    val opening = CountDownLatch(1)
    val opened = CountDownLatch(1)
    library(path = folder.databasePath("waiting.db")) {
      opening.countDown()
      check(opened.await(5, SECONDS))
    }.use { connection ->
      withWorkers { workers ->
        val opener = workers.submit { names(connection).execute() }
        check(opening.await(5, SECONDS))
        val wait = assertThrows(WriterWait::class.java) { namesAroundDelete(connection = connection) }
        opened.countDown()
        opener.get(5, SECONDS)

        assertWithMessage("waited for the database")
          .that(
            namesAroundDelete(
              connection = connection,
              grant = wait
            )
          )
          .isEqualTo((listOf("Ada", "Grace") to listOf("Ada", "Grace")) to listOf("Grace"))
      }
    }
  }

  @Test
  fun `a run joins the transaction or snapshot query around it`() {
    library().use { connection ->
      val names = query { names(connection).execute() }.usingConnection(connection)

      val inTransaction = connection
        .newTransaction()
        .use {
          delete(
            connection = connection,
            id = 1
          )
          names.execute()
        }
      val inSnapshotQuery = query {
        val first = names.execute()
        onOtherThread {
          delete(
            connection = connection,
            id = 2
          )
        }
        listOf(first, names.execute(), names(connection).execute())
      }
        .usingConnection(connection)
        .execute()

      assertThat(inTransaction to inSnapshotQuery)
        .isEqualTo(listOf("Grace") to List(3) { listOf("Ada", "Grace") })
    }
  }

  @Test
  fun `queries that name no connection use the one of the snapshot query`() {
    val previousConnection = SqliteMagic.defaultConnection
    library().use { connection ->
      library(path = folder.databasePath("default.db")).use { default ->
        try {
          SqliteMagic.defaultConnection = default
          (DELETE FROM AUTHOR).execute()
          val names = query { (SELECT COLUMN AUTHOR.NAME FROM AUTHOR).execute() }

          assertThat(listOf(names, names.usingConnection(connection)).map(SnapshotQuery<List<String>>::execute))
            .containsExactly(emptyList<String>(), listOf("Ada", "Grace"))
            .inOrder()
        } finally {
          SqliteMagic.defaultConnection = previousConnection
        }
      }
    }
  }

  @Test
  fun `what a run cannot read from its state fails and leaves the connection usable`() {
    library().use { connection ->
      library(path = folder.databasePath("other.db")).use { other ->
        val readOnly = "A snapshot query can only read"
        val oneConnection = "A snapshot query reads one connection. Run queries of another connection outside it."
        val cases = mapOf<String, Pair<() -> Any?, String>>(
          "write" to ({
            delete(
              connection = connection,
              id = 1
            )
          } to readOnly),
          "transaction" to ({ connection.newTransaction() } to readOnly),
          "query of another connection" to ({ names(other).execute() } to oneConnection),
          "snapshot query of another connection" to ({
            query { }
              .usingConnection(other)
              .execute()
          } to oneConnection),
          "temporary table" to (sessions(connection)::execute to
              "A snapshot query cannot read temporary tables or views outside a transaction")
        )

        val failures = cases.mapValues { (_, case) ->
          val query = query(case.first).usingConnection(connection)
          assertThrows(IllegalStateException::class.java) { query.execute() }.message
        }
        delete(
          connection = connection,
          id = 1
        )

        assertThat(failures to names(connection).execute())
          .isEqualTo(cases.mapValues { (_, case) -> case.second } to listOf("Grace"))
      }
    }
  }

  @Test
  fun `temporary tables are read in a transaction`() {
    library().use { connection ->
      val sessions = query { sessions(connection).execute() }.usingConnection(connection)

      val inTransaction = connection
        .newTransaction()
        .use { sessions.execute() }

      assertThat(inTransaction).containsExactly("draft")
    }
  }

  @Test
  fun `raw SQL without tables runs once but cannot be observed`() {
    library().use { connection ->
      val total = query {
        (SELECT RAW "SELECT count(*) FROM author")
          .readAs(LONG)
          .execute()
      }.usingConnection(connection)

      val failure = assertThrows(IllegalStateException::class.java) {
        ReactiveAdapterSupport.run(total.observation().query)
      }

      assertThat(total.execute() to failure.message).isEqualTo(
        listOf(2L) to "Define the tables of raw SQL with observes() to read it in an observed snapshot query"
      )
    }
  }

  @Test
  fun `an observation follows the tables that its last run read`() {
    library().use { connection ->
      var readsBooks = true
      val observation = query {
        when {
          readsBooks -> titles(connection).execute()
          else -> names(connection).execute()
        }
      }
        .usingConnection(connection)
        .observation()
      val recorder = TriggerRecorder()
      val registration = observation.register(
        connection = connection,
        observer = recorder
      )
      val changeBoth = {
        connection.sendTableTrigger("author")
        connection.sendTableTrigger("book")
        recorder
          .triggers
          .toList()
      }

      val beforeFirstRun = changeBoth()
      ReactiveAdapterSupport.run(observation.query)
      val afterBooks = changeBoth()
      readsBooks = false
      ReactiveAdapterSupport.run(observation.query)
      val afterNames = changeBoth()
      registration.close()

      assertThat(listOf(beforeFirstRun, afterBooks, afterNames, changeBoth())).isEqualTo(
        listOf(
          emptyList(),
          listOf(setOf("book")),
          listOf(setOf("book"), setOf("author")),
          listOf(setOf("book"), setOf("author"))
        )
      )
    }
  }

  @Test
  fun `a change committed during a run signals another run when the run read the table before or after it`() {
    val cases = mapOf<String, Pair<(DbConnectionImpl, () -> Unit) -> Unit, Int>>(
      "read before the change" to ({ connection: DbConnectionImpl, change: () -> Unit ->
        names(connection).execute()
        change()
      } to 1),
      "read after the change from the older state" to ({ connection: DbConnectionImpl, change: () -> Unit ->
        titles(connection).execute()
        change()
        check(names(connection).execute().size == 2)
      } to 1),
      "not read" to ({ connection: DbConnectionImpl, change: () -> Unit ->
        titles(connection).execute()
        change()
      } to 0)
    )

    for ((label, case) in cases) {
      val (block, signals) = case
      library(path = folder.databasePath("$label.db")).use { connection ->
        val observation = query {
          block(connection) {
            onOtherThread {
              delete(
                connection = connection,
                id = 1
              )
            }
          }
        }
          .usingConnection(connection)
          .observation()
        val recorder = TriggerRecorder()
        observation.register(
          connection = connection,
          observer = recorder
        )

        ReactiveAdapterSupport.run(observation.query)

        assertWithMessage(label)
          .that(recorder.triggers)
          .hasSize(signals)
      }
    }
  }

  @Test
  fun `a run that is no longer needed stops before its next query`() {
    library().use { connection ->
      var isDisposed = false
      var ranSecondQuery = false
      val query = query {
        names(connection).execute()
        isDisposed = true
        names(connection).execute()
        ranSecondQuery = true
      }.usingConnection(connection)

      assertThrows(CancellationException::class.java) {
        ReactiveAdapterSupport.run(
          query = ReactiveAdapterSupport.execution(query),
          isDisposed = { isDisposed }
        )
      }

      assertThat(ranSecondQuery).isFalse()
    }
  }

  private fun namesAroundDelete(
    connection: DbConnection,
    grant: WriterWait? = null
  ): Pair<Pair<List<String>, List<String>>, List<String>> {
    val names = names(connection)
    val call = ReactiveAdapterSupport.beginWriterCall(
      connection = connection,
      grant = grant
    )
    val seen = try {
      query {
        val first = names.execute()
        onOtherThread {
          delete(
            connection = connection,
            id = 1
          )
        }
        first to names.execute()
      }
        .usingConnection(connection)
        .execute()
    } finally {
      ReactiveAdapterSupport.endWriterCall(call)
    }
    return seen to names.execute()
  }

  private fun library(
    path: String = folder.databasePath(),
    readerConnections: Int = 4,
    configureConnection: ((SQLiteConnection) -> Unit)? = null
  ) = testDbConnection(
    database = TestGeneratedDatabase(
      tableCount = 1,
      schema = listOf(
        "CREATE TABLE author (id INTEGER PRIMARY KEY, name TEXT NOT NULL, publisher INTEGER)",
        "INSERT INTO author VALUES (1, 'Ada', NULL), (2, 'Grace', NULL)",
        "CREATE TABLE book (id INTEGER PRIMARY KEY, title TEXT NOT NULL, author INTEGER NOT NULL)",
        "INSERT INTO book VALUES (1, 'Dune', 1)"
      ),
      temporarySchema = listOf(
        "CREATE TEMPORARY TABLE session (value TEXT NOT NULL)",
        "INSERT INTO session VALUES ('draft')"
      )
    ),
    fileName = path,
    options = ConnectionOptions(
      readerConnections = readerConnections,
      configureConnection = configureConnection
    )
  )

  private fun names(connection: DbConnection) = (SELECT COLUMN AUTHOR.NAME FROM AUTHOR ORDER_BY AUTHOR.ID.ASC())
    .usingConnection(connection)

  private fun titles(connection: DbConnection) = (SELECT COLUMN BOOK.TITLE FROM BOOK)
    .usingConnection(connection)
    .compile()

  private fun sessions(connection: DbConnection) = (SELECT RAW "SELECT value FROM session")
    .observes(SESSION)
    .readAs(STRING)
    .usingConnection(connection)

  private fun delete(connection: DbConnection, id: Long) = (DELETE FROM AUTHOR WHERE (AUTHOR.ID IS id))
    .usingConnection(connection)
    .execute()

  private fun onOtherThread(action: () -> Unit) = withWorkers { workers ->
    workers
      .submit(action)
      .get(5, SECONDS)
  }

  private companion object {
    val SESSION = object : Table<Unit>(
      name = "session",
      alias = null,
      temporary = true
    ) {}
  }
}
