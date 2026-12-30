package com.siimkinks.sqlitemagic

import android.database.SQLException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.MigrationAccountTable.Companion.MIGRATION_ACCOUNT
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

internal class TestBuilderTest {
  private val account = MigrationAccount(
    id = "alpha",
    label = "Personal"
  )

  @BeforeEach
  fun openDatabase() = SqliteMagic
    .testBuilder()
    .database(SqliteMagicDatabase())
    .driver(BundledSQLiteDriver())
    .openDefaultConnection()

  @AfterEach
  fun disableLogging() = SqliteMagic.setLoggingEnabled(false)

  @RepeatedTest(2)
  fun `every test starts with an empty database`() {
    account
      .insert()
      .execute()

    assertThat((SELECT FROM MIGRATION_ACCOUNT).execute()).containsExactly(account)
  }

  @Test
  fun `a logged failure keeps the message of SQLite`() {
    SqliteMagic.setLoggingEnabled(true)
    account
      .insert()
      .execute()

    val failure = assertThrows<SQLException> {
      account
        .insert()
        .execute()
    }

    assertThat(failure)
      .hasMessageThat()
      .contains("UNIQUE constraint failed: migration_account.")
  }
}
