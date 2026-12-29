package com.siimkinks.sqlitemagic.migration

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlin.test.Test
import kotlin.test.assertEquals

internal class MigrationScriptExecutorTest {
  @Test
  fun `only statements that end the transaction are rejected`() {
    val failed = listOf(
      "COMMIT",
      "/* c */ end;",
      "ROLLBACK",
      "ROLLBACK TO before_change",
      "SAVEPOINT before_change",
      "CREATE TABLE note (id INTEGER PRIMARY KEY)"
    ).filter { statement ->
      val connection = BundledSQLiteDriver().open(":memory:")
      try {
        MigrationScriptExecutor(
          scripts = {
            MigrationScript(
              lines = sequenceOf("BEGIN", "SAVEPOINT before_change", statement),
              source = AutoCloseable {}
            )
          },
          connection = connection
        )
          .execute(
            plan = MigrationPlanner.plan(
              fromVersion = 1,
              toVersion = 2
            ),
            createTargetViews = {},
            onScript = {}
          )
        false
      } catch (_: MigrationException) {
        true
      } finally {
        connection.close()
      }
    }

    assertEquals(
      expected = listOf("COMMIT", "/* c */ end;", "ROLLBACK"),
      actual = failed
    )
  }
}
