package com.siimkinks.shared.database

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.MigrationValidationPath
import com.siimkinks.sqlitemagic.NoteTable.Companion.NOTE
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.SqliteMagicDatabase
import com.siimkinks.sqlitemagic.SqliteMagicMigrationDatabase
import com.siimkinks.sqlitemagic.SqliteMagicMigrationTestHelper
import com.siimkinks.sqlitemagic.internal.InternalSqliteMagicApi
import com.siimkinks.sqlitemagic.testBuilder
import org.junit.jupiter.api.Test
import java.io.File

internal class SharedMigrationTest {
  @Test
  fun `retained releases migrate to the current release`() {
    SqliteMagicMigrationTestHelper(
      descriptor = SqliteMagicMigrationDatabase,
      driver = BundledSQLiteDriver()
    ).use { helper ->
      assertThat(helper.validateAllMigrations().paths)
        .containsExactly(
          MigrationValidationPath(
            fromVersion = 1,
            toVersion = 2
          )
        )
    }
  }

  @Test
  @OptIn(InternalSqliteMagicApi::class)
  fun `the application opens the scripts from its generated code`() {
    val database = SqliteMagicDatabase()

    assertThat(
      listOf(
        database.migrationScript(
          name = "2.sql",
          isDebug = false
        ),
        database.migrationScript(
          name = "1001.sql",
          isDebug = true
        )
      )
    ).isEqualTo(
      listOf("db/migrations/2.sql", "db/debug/shared/1001.sql")
        .map { File(it).readLines() }
    )
  }

  @Test
  fun `the plugin adds the test builder`() {
    SqliteMagic
      .testBuilder()
      .database(SqliteMagicDatabase())
      .driver(BundledSQLiteDriver())
      .openDefaultConnection()

    assertThat((SELECT FROM NOTE).execute()).isEmpty()
  }
}
