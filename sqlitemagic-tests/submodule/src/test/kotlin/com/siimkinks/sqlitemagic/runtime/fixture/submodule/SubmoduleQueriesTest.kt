package com.siimkinks.sqlitemagic.runtime.fixture.submodule

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.google.common.truth.Truth.assertThat
import com.siimkinks.sqlitemagic.SELECT
import com.siimkinks.sqlitemagic.SqliteMagic
import com.siimkinks.sqlitemagic.SqliteMagicDatabase
import com.siimkinks.sqlitemagic.SubmodulePersistentValueTable.Companion.SUBMODULE_PERSISTENT_VALUE
import com.siimkinks.sqlitemagic.annotation.Database
import com.siimkinks.sqlitemagic.insert
import com.siimkinks.sqlitemagic.testBuilder
import org.junit.jupiter.api.Test

@Database(
  name = "submodule-test.db",
  submodules = [SubmoduleDatabaseConfig::class]
)
internal class SubmoduleQueriesTest {
  @Test
  fun `a library module tests its models on a database of its own`() {
    SqliteMagic
      .testBuilder()
      .database(SqliteMagicDatabase())
      .driver(BundledSQLiteDriver())
      .openDefaultConnection()
    val value = SubmodulePersistentValue(
      id = "first",
      value = "alpha"
    )

    value
      .insert()
      .execute()

    assertThat((SELECT FROM SUBMODULE_PERSISTENT_VALUE).execute()).containsExactly(value)
  }
}
