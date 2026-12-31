package com.siimkinks.sqlitemagic.runtime.contract.query

import com.google.common.truth.Truth.assertWithMessage
import com.siimkinks.sqlitemagic.DbConnection
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.SimpleMutableEntityTable.Companion.SIMPLE_MUTABLE_ENTITY
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.SqliteMagicDatabase
import com.siimkinks.sqlitemagic.fixture.model.SimpleMutableEntity
import com.siimkinks.sqlitemagic.insert
import com.siimkinks.sqlitemagic.query
import com.siimkinks.sqlitemagic.runtime.support.openNamedConnection
import com.siimkinks.sqlitemagic.runtime.support.withNamedDatabase
import com.siimkinks.sqlitemagic.testDriver
import org.junit.Test
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread

private const val SNAPSHOT_DATABASE_NAME = "snapshot-query-runtime.db"

internal class SnapshotQueryRuntimeTest {
  @Test
  fun everyQueryReadsOneStateWhileAnotherConnectionWrites() {
    for (readerConnections in listOf(4, 0)) {
      withNamedDatabase(SNAPSHOT_DATABASE_NAME) { application ->
        SqliteMagic
          .builder(application)
          .name(SNAPSHOT_DATABASE_NAME)
          .database(SqliteMagicDatabase())
          .driver(testDriver())
          .readerConnections(readerConnections)
          .openNewConnection()
          .use { connection ->
            openNamedConnection(
              application = application,
              databaseName = SNAPSHOT_DATABASE_NAME
            )
            .use { other ->
              insert(
                connection = other,
                value = "before"
              )
              val values = (SELECT COLUMN SIMPLE_MUTABLE_ENTITY.VALUE FROM SIMPLE_MUTABLE_ENTITY)
                .usingConnection(connection)
              val total = (SELECT FROM SIMPLE_MUTABLE_ENTITY)
                .usingConnection(connection)
                .count()

              val (duringWrite, countDuringWrite) = query {
                val first = values.execute()
                thread {
                  insert(
                    connection = other,
                    value = "during"
                  )
                }
                .join(SECONDS.toMillis(10))
                listOf(first, values.execute()) to total.execute()
              }
              .usingConnection(connection)
              .execute()

              assertWithMessage("$readerConnections readers")
                .that(listOf(duringWrite, countDuringWrite, values.execute(), total.execute()))
                .isEqualTo(
                  listOf(
                    listOf(listOf("before"), listOf("before")),
                    1L,
                    listOf("before", "during"),
                    2L
                  )
                )
            }
          }
      }
    }
  }

  private fun insert(connection: DbConnection, value: String) = SimpleMutableEntity(value = value)
    .insert()
    .usingConnection(connection)
    .execute()
}
