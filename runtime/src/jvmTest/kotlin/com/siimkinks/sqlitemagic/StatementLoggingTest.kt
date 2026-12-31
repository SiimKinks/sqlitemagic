package com.siimkinks.sqlitemagic

import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.ConflictAlgorithm.Companion.CONFLICT_IGNORE
import com.siimkinks.sqlitemagic.internal.QueryObservation
import com.siimkinks.sqlitemagic.internal.ReactiveAdapterSupport
import org.junit.Test

internal class StatementLoggingTest {
  @Test
  fun `queries and statements log their SQL, time and known row count`() {
    val operations = mapOf<String, (DbConnection) -> Any?>(
      "list" to { names(it).execute() },
      "first row" to {
        names(it)
          .takeFirst()
          .execute()
      },
      "rows read by the caller" to { connection ->
        names(connection)
          .compile()
          .useRows { it.count() }
      },
      "nested lists" to {
        SELECT
          .COLUMNS((SELECT COLUMN AUTHOR.NAME FROM AUTHOR).asList(), 7L.asValue())
          .usingConnection(it)
          .execute()
      },
      "update" to {
        (UPDATE TABLE AUTHOR SET (AUTHOR.NAME to "Alan"))
          .usingConnection(it)
          .execute()
      },
      "ignored insert that reads the row ID" to {
        (INSERT OR CONFLICT_IGNORE INTO AUTHOR)
          .COLUMNS(AUTHOR.ID, AUTHOR.NAME)
          .VALUES(1L, "Ada")
          .readRowId()
          .usingConnection(it)
          .execute()
      }
    )

    assertThat(operations.mapValues { (_, operation) -> loggedBy(operation) }).isEqualTo(
      mapOf(
        "list" to listOf("QUERY <time>, 2 rows: $NAMES_SQL"),
        "first row" to listOf("QUERY <time>: $NAMES_SQL LIMIT 1"),
        "rows read by the caller" to listOf("QUERY <time>: $NAMES_SQL"),
        "nested lists" to listOf("QUERY <time>, 1 row: SELECT ?"),
        "update" to listOf(
          """STATEMENT <time>, 2 rows: UPDATE "main"."author" SET "name" = ?""",
          "TRIGGER [author]"
        ),
        "ignored insert that reads the row ID" to listOf(
          """STATEMENT <time>, 0 rows: INSERT OR IGNORE INTO "main"."author" ("id", "name") VALUES (?, ?)"""
        )
      )
    )
  }

  @Test
  fun `a change logs each observed query that it reaches`() {
    val observations = mapOf<String, (DbConnection) -> QueryObservation<*>>(
      NAMES_SQL to {
        names(it)
          .compile()
          .observation()
      },
      "query { }" to { connection ->
        query { names(connection).execute() }
          .usingConnection(connection)
          .observation()
      }
    )

    assertThat(observations.mapValues { (_, observe) -> loggedByChanges(observe) }).isEqualTo(
      observations.mapValues { (description) ->
        listOf(
          "TRIGGER [author]",
          "NOTIFY [author]: $description",
          "NOTIFY [author]: $description",
          "TRIGGER [book]"
        )
      }
    )
  }

  private fun loggedBy(operation: (DbConnection) -> Any?) = library().use { connection ->
    names(connection).execute()
    logged { operation(connection) }
  }

  private fun loggedByChanges(observe: (DbConnection) -> QueryObservation<*>) = library().use { connection ->
    val observation = observe(connection)
    repeat(2) {
      observation.register(
        connection = connection,
        observer = TriggerRecorder()
      )
    }
    ReactiveAdapterSupport.run(observation.query)
    logged {
      connection.sendTableTrigger("author")
      connection.sendTableTrigger("book")
    }
  }

  private fun logged(operation: () -> Unit) = withLogger(loggingEnabled = true) { logger ->
    operation()
    logger.untimedMessages()
  }

  private fun library() = testDbConnection(
    TestGeneratedDatabase(
      tableCount = 1,
      schema = listOf(
        "CREATE TABLE author (id INTEGER PRIMARY KEY, name TEXT NOT NULL, publisher INTEGER)",
        "INSERT INTO author VALUES (1, 'Ada', NULL), (2, 'Grace', NULL)"
      )
    )
  )

  private fun names(connection: DbConnection) = (SELECT COLUMN AUTHOR.NAME FROM AUTHOR ORDER_BY AUTHOR.ID.ASC())
    .usingConnection(connection)
}

private const val NAMES_SQL = """SELECT "author"."name" FROM "main"."author" ORDER BY "author"."id" ASC"""
